package consenso;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Clúster local para desarrollo (como {@code ClusterSmoke}): N procesos {@code mainserver.node.Main} en 127.0.0.1 con
 * puertos libres, cada corrida en su propia carpeta de datos nueva (D-34). Solo pasa el nombre del algoritmo a
 * {@code --algorithm}: no sabe nada de VR, Tendermint, Narwhal ni HotStuff.
 *
 * <p>Los procesos son del banco de pruebas: puede matarlos y relanzarlos ({@link #matar}, {@link #relanzar}), que es
 * lo que usa la medición del tiempo de recuperación. En un despliegue remoto eso lo hace la consola (D-17).
 *
 * <p>Hilos: ninguno propio. Los métodos se llaman desde el hilo principal y desde el inyector de fallas, nunca a la
 * vez sobre el mismo nodo; {@code procesos} es un mapa sincronizado.
 */
public final class ClusterLocal implements AutoCloseable {
    private final String algoritmo;
    private final Path carpeta;
    private final Path config;
    private final Path datos;
    private final String corrida;
    private final String classes;
    private final List<String> opcionesJvm;
    private final List<Nodo> nodos;
    private final Map<Integer, Process> procesos = Collections.synchronizedMap(new LinkedHashMap<>());

    private ClusterLocal(String algoritmo, Path carpeta, String classes, List<String> opcionesJvm, List<Nodo> nodos,
            Path config, String corrida) {
        this.algoritmo = algoritmo;
        this.carpeta = carpeta;
        this.config = config;
        this.datos = carpeta.resolve("datos");
        this.classes = classes;
        this.opcionesJvm = opcionesJvm;
        this.nodos = nodos;
        this.corrida = corrida;
    }

    /**
     * Prepara (sin arrancar) un clúster de {@code n} instancias en {@code carpeta}, que debe ser nueva o vacía.
     * {@code extra}: claves de configuración adicionales ({@code vr.heartbeat=50}, …).
     */
    public static ClusterLocal preparar(String algoritmo, int n, Path carpeta, Path classes, List<String> opcionesJvm,
            List<String> extra) throws IOException {
        if (!Files.isDirectory(classes.resolve("mainserver"))) {
            throw new IOException("no encuentro las clases de MainServer en " + classes
                    + " (compila con mainserver-java/build.sh o usa --classes)");
        }
        Files.createDirectories(carpeta);
        List<Nodo> nodos = new ArrayList<>();
        StringBuilder p = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            Nodo nd = new Nodo(i, "127.0.0.1", puertoLibre(), puertoLibre(), puertoLibre());
            nodos.add(nd);
            p.append("node.").append(i).append("=127.0.0.1:").append(nd.puertoClientes()).append(':')
                    .append(nd.puertoConsenso()).append(':').append(nd.puertoArchivos()).append('\n');
        }
        for (String e : extra) p.append(e).append('\n');
        Path cfg = carpeta.resolve("cluster.properties");
        Files.write(cfg, p.toString().getBytes(StandardCharsets.UTF_8));
        String corrida = "bench" + (System.currentTimeMillis() % 1_000_000);
        return new ClusterLocal(algoritmo, carpeta, classes.toAbsolutePath().toString(), opcionesJvm,
                Collections.unmodifiableList(nodos), cfg, corrida);
    }

    public List<Nodo> nodos() {
        return nodos;
    }

    public Path carpeta() {
        return carpeta;
    }

    public Path config() {
        return config;
    }

    public String corrida() {
        return corrida;
    }

    /** Arranca todas las instancias. */
    public void arrancar() throws IOException {
        for (Nodo n : nodos) lanzar(n);
    }

    private void lanzar(Nodo n) throws IOException {
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        List<String> cmd = new ArrayList<>();
        cmd.add(java);
        cmd.addAll(opcionesJvm);
        cmd.add("-cp");
        cmd.add(classes);
        cmd.add("mainserver.node.Main");
        cmd.add("--config");
        cmd.add(config.toString());
        cmd.add("--id");
        cmd.add(String.valueOf(n.id()));
        cmd.add("--algorithm");
        cmd.add(algoritmo);
        cmd.add("--run");
        cmd.add(corrida);
        cmd.add("--data");
        cmd.add(datos.toString());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(carpeta.resolve("nodo-" + n.id() + ".log").toFile()));
        procesos.put(n.id(), pb.start());
    }

    /** Espera a que todas las instancias vivas estén activas ({@code estado 1} de {@code STATE_RESP}). */
    public void esperarActivas(long plazoMs) throws InterruptedException, IOException {
        long fin = System.nanoTime() + plazoMs * 1_000_000L;
        while (System.nanoTime() < fin) {
            int activas = 0;
            for (Nodo n : nodos) {
                Process p = procesos.get(n.id());
                if (p != null && !p.isAlive()) {
                    throw new IOException("el nodo " + n.id() + " terminó con código " + p.exitValue() + " (ver "
                            + carpeta.resolve("nodo-" + n.id() + ".log") + ")");
                }
                Cable.Estado e = Verificador.consultar(n, 500);
                if (e != null && e.estado() == 1) activas++;
            }
            if (activas == nodos.size()) return;
            Thread.sleep(100);
        }
        throw new IOException("las instancias no pasaron a activas en " + plazoMs + " ms (ver " + carpeta + ")");
    }

    /** PIDs de las instancias vivas, por id. */
    public Map<Integer, Long> pids() {
        Map<Integer, Long> m = new LinkedHashMap<>();
        synchronized (procesos) {
            for (Map.Entry<Integer, Process> e : procesos.entrySet()) {
                if (e.getValue().isAlive()) m.put(e.getKey(), e.getValue().pid());
            }
        }
        return m;
    }

    /** Mata abruptamente ({@code destroyForcibly}, como {@code KILL} de la consola) y espera a que muera. */
    public void matar(int id) throws InterruptedException {
        Process p = procesos.get(id);
        if (p == null) throw new IllegalArgumentException("no hay un proceso del nodo " + id);
        p.destroyForcibly();
        p.waitFor();
    }

    /** Relanza una instancia muerta con la misma configuración y la misma carpeta de datos (su WAL). */
    public void relanzar(int id) throws IOException {
        for (Nodo n : nodos) {
            if (n.id() == id) {
                lanzar(n);
                return;
            }
        }
        throw new IllegalArgumentException("nodo desconocido " + id);
    }

    @Override
    public void close() {
        synchronized (procesos) {
            for (Process p : procesos.values()) p.destroyForcibly();
        }
        synchronized (procesos) {
            for (Process p : procesos.values()) {
                try {
                    p.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    static int puertoLibre() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }
}
