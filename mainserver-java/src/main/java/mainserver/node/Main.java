package mainserver.node;

import mainserver.config.ClusterConfig;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Nodo de consenso de MainServer (adaptado del nodo Java de Dog Messenger). Línea de comando común a los 4 lenguajes (protocolo-cable.md §9):
 *
 * <pre>
 *   mainserver.node.Main --config &lt;archivo&gt; --id &lt;n&gt; --algorithm vr|tendermint|narwhal|hotstuff --run &lt;corrida&gt; --data &lt;carpeta&gt; [--sin-ventana]
 *   mainserver.node.Main --replay &lt;archivo.wal&gt;
 * </pre>
 *
 * <p>{@code --sin-ventana}: el monitor del log se imprime en la consola en lugar de abrir la ventana (D-36). Sin
 * entorno gráfico pasa lo mismo aunque no se indique.
 *
 * <p>El núcleo no depende de ningún algoritmo: el motor se carga por nombre ({@code mainserver.vr.VrEngine},
 * {@code mainserver.vr.VrEngine}, {@code mainserver.tendermint.TendermintEngine}).
 */
public final class Main {
    private Main() {}

    private static final List<Runnable> onAbort = new CopyOnWriteArrayList<>();

    static void onAbort(Runnable r) {
        onAbort.add(r);
    }

    /** Aborta: una línea con el motivo en la salida de error, código 1, sin dejar puertos abiertos (§9). */
    public static void abort(String reason) {
        System.err.println("abortado: " + reason.replace('\n', ' '));
        System.err.flush();
        for (Runnable r : onAbort) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
                // abortando de todos modos
            }
        }
        Runtime.getRuntime().halt(1);
    }

    /** Por número de algoritmo (interfaces.md §1.2): 1 era Raft y queda reservado (D-5). */
    static final String[] ALGORITHMS = {null, null, "vr", "tendermint", "narwhal", "hotstuff"};
    static final String[] ENGINES = {null, null, "mainserver.vr.VrEngine", "mainserver.tendermint.TendermintEngine",
        "mainserver.narwhal.NarwhalEngine", "mainserver.hotstuff.HotStuffEngine"};

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Throwable t) {
            abort("error al arrancar: " + t);
        }
    }

    private static void run(String[] args) throws Exception {
        for (String a : args) {
            if (a.equals("--replay")) {
                if ((args.length != 2 && args.length != 3) || !args[0].equals("--replay"))
                    abort("--replay va solo: --replay <archivo.wal> [instancias, 4 por omisión]");
                replay(Paths.get(args[1]), args.length == 3 ? Integer.parseInt(args[2]) : 4);
                return;
            }
        }
        Map<String, String> opts = new HashMap<>();
        boolean sinVentana = false;
        for (int i = 0; i < args.length; i++) {
            String k = args[i];
            if (k.equals("--sin-ventana")) {
                sinVentana = true;
                continue;
            }
            if (!k.equals("--config") && !k.equals("--id") && !k.equals("--algorithm") && !k.equals("--run")
                    && !k.equals("--data")) abort("argumento desconocido: " + k + usage());
            if (i + 1 >= args.length) abort("falta el valor de " + k + usage());
            if (opts.put(k, args[++i]) != null) abort(k + " repetido" + usage());
        }
        for (String k : new String[] {"--config", "--id", "--algorithm", "--run", "--data"})
            if (!opts.containsKey(k)) abort("falta " + k + usage());

        int id;
        try {
            id = Integer.parseInt(opts.get("--id"));
        } catch (NumberFormatException e) {
            id = -1;
        }
        if (id < 1 || id > 255) abort("--id debe ser un entero de 1 a 255: «" + opts.get("--id") + "»");
        int alg = -1;
        for (int i = 0; i < ALGORITHMS.length; i++) if (opts.get("--algorithm").equals(ALGORITHMS[i])) alg = i;
        if (alg < 0) abort("--algorithm debe ser vr, tendermint, narwhal o hotstuff: «" + opts.get("--algorithm") + "»");
        String run = opts.get("--run");
        // INTERPRETACIÓN #17: la corrida es un nombre de carpeta (wal.md §1): no puede ser vacía ni llevar separadores.
        if (run.isEmpty() || run.contains("/") || run.contains("\\") || run.equals(".") || run.equals(".."))
            abort("--run inválido: «" + run + "»");

        ClusterConfig cfg;
        try {
            cfg = ClusterConfig.load(Paths.get(opts.get("--config")));
        } catch (IOException e) {
            abort("no se puede leer la configuración " + opts.get("--config") + ": " + e.getMessage());
            return;
        }
        ClusterConfig.NodeAddress me = cfg.node(id);
        if (me == null) abort("el id " + id + " no está en la configuración " + opts.get("--config"));
        if (!isLocal(me.host)) abort("el host " + me.host + " del nodo " + id + " no es una dirección de esta máquina");

        Path data = Paths.get(opts.get("--data"));
        String algName = ALGORITHMS[alg];
        Wal wal;
        try {
            wal = Wal.open(Wal.pathFor(data, run, id, algName), alg, id, run, Node::log);
        } catch (Wal.WalException e) {
            abort(e.getMessage());
            return;
        }
        Node node = new Node(id, alg, algName, run, cfg, wal, data);
        node.bind();
        try {
            Class.forName(ENGINES[alg]);
        } catch (ClassNotFoundException e) {
            abort("el nodo Java todavía no implementa " + algName);
        }
        node.start(ENGINES[alg]);
        MonitorNodo.iniciar(node, sinVentana);
        // Los hilos del nodo son demonios: el principal se queda esperando.
        Thread.currentThread().join();
    }

    private static String usage() {
        return " (uso: --config <archivo> --id <n> --algorithm vr|tendermint|narwhal|hotstuff --run <corrida> --data <carpeta>"
                + " [--sin-ventana])";
    }

    static boolean isLocal(String host) {
        try {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                if (a.isLoopbackAddress() || a.isAnyLocalAddress() || NetworkInterface.getByInetAddress(a) != null)
                    return true;
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    /** {@code --replay}: aplica un WAL de kit a una máquina de estados vacía e imprime el hash del estado. */
    static void replay(Path file, int instancias) {
        Wal.Contents c;
        try {
            c = Wal.read(file);
        } catch (Wal.WalException e) {
            abort(e.getMessage());
            return;
        } catch (IOException e) {
            abort("no se puede leer " + file + ": " + e.getMessage());
            return;
        }
        if (c.header.algorithm != Wal.KIT)
            abort("--replay solo acepta un WAL de kit (algoritmo 0) y este es de " + Wal.algoName(c.header.algorithm));
        // INTERPRETACIÓN #20: la cola dañada se descarta al leer, pero --replay no modifica el archivo.
        if (c.validEnd < c.fileSize)
            System.err.println("WAL: se descartan " + (c.fileSize - c.validEnd) + " bytes de cola dañada");
        StateMachine sm = new MaquinaEstados(instancias);
        long expected = 1;
        for (Wal.Record r : c.records) {
            if (r.type != 1) abort("registro de tipo desconocido en un WAL de kit: " + r.type);
            try {
                In in = new In(r.payload);
                long index = in.u64();
                byte[] entry = in.bytes();
                in.end();
                // INTERPRETACIÓN #18: un índice fuera de orden en un WAL de kit hace abortar (wal.md §6: sin huecos).
                if (index != expected) abort("índice " + index + " fuera de orden en el WAL de kit; esperaba " + expected);
                sm.apply(index, entry);
                expected++;
            } catch (In.Malformed m) {
                abort("registro ENTRADA_CONFIRMADA mal formado: " + m.getMessage());
            }
        }
        System.out.println(Hex.of(sm.stateHash()));
        System.out.flush();
        System.exit(0);
    }
}
