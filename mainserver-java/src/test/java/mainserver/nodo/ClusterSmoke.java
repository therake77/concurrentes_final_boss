package mainserver.nodo;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import mainserver.node.Hashes;
import mainserver.node.MaquinaEstados;
import mainserver.wire.FileType;
import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import mainserver.wire.MessageType;
import mainserver.wire.Sobre;
import mainserver.wire.WireReader;
import mainserver.wire.WireWriter;

/**
 * Prueba de humo del núcleo de {@code MainServer} en una PC (adaptada de la de Dog): 4 procesos
 * {@code mainserver.node.Main} en 127.0.0.1 con puertos libres.
 *
 * <ol>
 *   <li>Los 4 nodos pasan a activos.</li>
 *   <li>Un cliente propone entradas por {@code SUBMIT} siguiendo los {@code REDIRECT}; otro, conectado a otro nodo,
 *       recibe los {@code EVENT}.</li>
 *   <li>Se sube un blob al almacén por un nodo y se lee por otro.</li>
 *   <li>Se mata al líder (o primario o proponente) y se sigue proponiendo.</li>
 *   <li>Se relanza y los 4 coinciden en el {@code hashHistorial} de {@code STATE_REQ}.</li>
 * </ol>
 *
 * <pre>./build.sh run mainserver.nodo.ClusterSmoke vr|tendermint|narwhal|hotstuff</pre>
 */
public final class ClusterSmoke {
    private ClusterSmoke() {}

    static final int N = 4;

    static final class Node {
        final int id;
        final int clientPort, consensusPort, filesPort;
        Process proc;

        Node(int id, int c, int k, int f) {
            this.id = id;
            this.clientPort = c;
            this.consensusPort = k;
            this.filesPort = f;
        }
    }

    static final class State {
        int id, estado, rol, leader;
        long epoch, round, commit, last;
        String hash;

        @Override
        public String toString() {
            return "nodo " + id + " estado " + estado + " rol " + rol + " época " + epoch + " ronda " + round + " líder "
                    + leader + " confirmado " + commit + " último " + last + " hash " + hash.substring(0, 12);
        }
    }

    public static void main(String[] args) throws Exception {
        String alg = args.length > 0 ? args[0] : "vr";
        Path dir = Files.createTempDirectory("mainserver-smoke-" + alg);
        String run = "smoke" + System.currentTimeMillis() % 100000;
        List<Node> nodes = new ArrayList<>();
        StringBuilder props = new StringBuilder();
        for (int i = 1; i <= N; i++) {
            Node n = new Node(i, freePort(), freePort(), freePort());
            nodes.add(n);
            props.append("node.").append(i).append("=127.0.0.1:").append(n.clientPort).append(':')
                    .append(n.consensusPort).append(':').append(n.filesPort).append('\n');
        }
        props.append("client.connect.timeout=1000\nclient.request.timeout=3000\n");
                props.append("vr.heartbeat=50\nvr.viewchange.timeout=400\n");
        props.append("tendermint.timeout.propose=300\ntendermint.timeout.propose.delta=100\n");
        props.append("tendermint.timeout.prevote=150\ntendermint.timeout.prevote.delta=50\n");
        props.append("tendermint.timeout.precommit=150\ntendermint.timeout.precommit.delta=50\n");
        props.append("tendermint.catchup.interval=150\n");
        props.append("narwhal.anchor.timeout=300\nnarwhal.round.grace=10\nnarwhal.sync.interval=200\n");
        props.append("narwhal.fetch.interval=100\n");
        props.append("hotstuff.timeout.view=600\nhotstuff.timeout.view.delta=200\n");
        props.append("hotstuff.catchup.interval=150\n");
        Path cfgFile = dir.resolve("cluster.properties");
        Files.write(cfgFile, props.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("clúster " + alg + " en " + dir);
        boolean ok = false;
        Suscriptor eventos = null;
        try {
            for (Node n : nodes) launch(n, alg, run, cfgFile, dir);
            waitUntil(() -> countActive(nodes) == N, 15000, "los 4 nodos activos");
            System.out.println("1) los 4 nodos están activos");

            eventos = new Suscriptor(nodes.get(N - 1).clientPort);
            Proponente p = new Proponente(nodes, "smoke-" + System.currentTimeMillis());
            for (int i = 0; i < 5; i++) p.proponer(("entrada " + i).getBytes(StandardCharsets.UTF_8));
            Suscriptor ev = eventos;
            waitUntil(() -> ev.recibidos.get() >= 5, 10000, "el suscriptor recibe 5 EVENT");
            System.out.println("2) 5 entradas confirmadas; el nodo " + N + " envió " + eventos.recibidos.get()
                    + " EVENT a su cliente");
            p.proponer(MaquinaEstados.CAMERA_ADD,
                    new WireWriter().u16(1).str("http://127.0.0.1:8081/video").str("Puerta").toBytes());
            String[] cat = new String[1];
            waitUntil(() -> (cat[0] = catalogo(nodes.get(1).clientPort)).contains("Puerta"), 5000,
                    "CATALOG del nodo 2 con la cámara");
            System.out.println("   CAMERA_ADD confirmada; CATALOG del nodo 2: " + cat[0]);

            byte[] blob = new byte[200 * 1024];
            new Random(7).nextBytes(blob);
            byte[] id = Hashes.sha256(blob);
            int copias = putBlob(nodes.get(0).filesPort, id, blob);
            byte[] leido = retry(() -> getBlob(nodes.get(2).filesPort, id));
            if (!Arrays.equals(blob, leido)) throw new AssertionError("el blob leído no coincide");
            System.out.println("3) blob de " + blob.length + " B subido por el nodo 1 (" + copias
                    + " copias) y leído igual desde el nodo 3");

            Node leader = null;
            for (Node n : nodes) {
                State s = state(n);
                if (s != null && s.rol == 2) leader = n;
            }
            if (leader == null) leader = nodes.get(0);
            leader.proc.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            System.out.println("4) maté al nodo " + leader.id + " (rol 2)");
            for (int i = 5; i < 10; i++) p.proponer(("entrada " + i).getBytes(StandardCharsets.UTF_8));
            System.out.println("   siguen confirmándose entradas sin el nodo " + leader.id);

            launch(leader, alg, run, cfgFile, dir);
            for (int i = 10; i < 13; i++) p.proponer(("entrada " + i).getBytes(StandardCharsets.UTF_8));
            waitUntil(() -> converged(nodes), 30000, "los 4 nodos con el mismo hashHistorial");
            System.out.println("5) relancé al nodo " + leader.id + "; los 4 coinciden:");
            for (Node n : nodes) System.out.println("   " + state(n));
            ok = true;
        } catch (Throwable t) {
            System.out.println("FALLA: " + t);
            for (Node n : nodes) {
                State s = n.proc != null && n.proc.isAlive() ? state(n) : null;
                System.out.println("   nodo " + n.id + ": " + (s == null ? "sin respuesta" : s.toString()));
            }
            System.out.println("   salidas de error en " + dir);
        } finally {
            if (eventos != null) eventos.cerrar();
            for (Node n : nodes) if (n.proc != null) n.proc.destroyForcibly();
        }
        System.out.println(ok ? "OK " + alg : "FALLA " + alg);
        System.exit(ok ? 0 : 1);
    }

    /** Cliente mínimo que propone entradas: sigue REDIRECT y cambia de nodo si el actual no responde. */
    static final class Proponente {
        private final List<Node> nodes;
        private final String origen;
        private long seq;
        private long reqId;
        private int actual;

        Proponente(List<Node> nodes, String origen) {
            this.nodes = nodes;
            this.origen = origen;
        }

        long proponer(byte[] texto) throws Exception {
            return proponer(MaquinaEstados.MANUAL_ENTRY,
                    new WireWriter().str(new String(texto, StandardCharsets.UTF_8)).toBytes());
        }

        long proponer(int tipo, byte[] cuerpo) throws Exception {
            byte[] entrada = new Sobre(tipo, origen, ++seq, cuerpo).codificar();
            Exception ultimo = null;
            for (int intento = 0; intento < 40; intento++) {
                Node n = nodes.get(actual);
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress("127.0.0.1", n.clientPort), 500);
                    s.setSoTimeout(3000);
                    FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
                    long r = ++reqId;
                    c.write(MessageType.SUBMIT, new WireWriter().u64(r).bytes(entrada).toBytes());
                    while (true) {
                        Frame f = c.read();
                        if (f.type == MessageType.EVENT) continue;
                        WireReader rd = new WireReader(f.payload);
                        if (f.type == MessageType.SUBMIT_OK) {
                            if (rd.u64() != r) continue;
                            return rd.u64();
                        }
                        if (f.type == MessageType.REDIRECT) {
                            int lider = rd.u8();
                            actual = indice(lider);
                            break;
                        }
                        if (f.type == MessageType.ERROR) {
                            int codigo = rd.u16();
                            ultimo = new IOException("ERROR " + codigo + " del nodo " + n.id);
                            actual = (actual + 1) % nodes.size();
                            Thread.sleep(200);
                            break;
                        }
                    }
                } catch (IOException e) {
                    ultimo = e;
                    actual = (actual + 1) % nodes.size();
                    Thread.sleep(200);
                }
            }
            throw new IOException("no se confirmó la entrada " + seq + ": " + ultimo);
        }

        private int indice(int id) {
            for (int i = 0; i < nodes.size(); i++) if (nodes.get(i).id == id) return i;
            return (actual + 1) % nodes.size();
        }
    }

    /** Conexión que solo cuenta los EVENT que le llegan. */
    static final class Suscriptor {
        final AtomicLong recibidos = new AtomicLong();
        private final Socket socket = new Socket();

        Suscriptor(int puerto) throws IOException {
            socket.connect(new InetSocketAddress("127.0.0.1", puerto), 1000);
            FrameCodec c = new FrameCodec(socket.getInputStream(), socket.getOutputStream());
            c.write(MessageType.SUBSCRIBE, new WireWriter().u64(1).u64(0).toBytes());
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        if (c.read().type == MessageType.EVENT) recibidos.incrementAndGet();
                    }
                } catch (IOException e) {
                    // cerrado
                }
            }, "suscriptor");
            t.setDaemon(true);
            t.start();
        }

        void cerrar() throws IOException {
            socket.close();
        }
    }

    /** Pide {@code CATALOG} y lo resume como texto. */
    static String catalogo(int puerto) throws Exception {
        return retry(() -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", puerto), 1000);
                s.setSoTimeout(5000);
                FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
                c.write(MessageType.CATALOG_REQ, new WireWriter().u64(9).toBytes());
                Frame f = c.read();
                if (f.type != MessageType.CATALOG) throw new IOException("CATALOG_REQ respondió el tipo " + f.type);
                WireReader r = new WireReader(f.payload);
                r.u64();
                StringBuilder b = new StringBuilder("índice " + r.u64() + ", embeddings v" + r.u32() + ", detector v"
                        + r.u32());
                int np = r.u16();
                for (int i = 0; i < np; i++) b.append(", persona ").append(r.u32()).append(' ').append(r.str());
                int nc = r.u16();
                for (int i = 0; i < nc; i++) b.append(", cámara ").append(r.u16()).append(' ').append(r.str()).append(' ').append(r.str());
                return b.toString();
            }
        });
    }

    static int putBlob(int puerto, byte[] id, byte[] datos) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", puerto), 1000);
            s.setSoTimeout(10000);
            FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
            c.write(FileType.FILE_PUT, new WireWriter().u64(1).bytes(id).bytes(datos).toBytes());
            Frame f = c.read();
            if (f.type != FileType.FILE_PUT_OK) throw new IOException("FILE_PUT respondió el tipo " + f.type);
            WireReader r = new WireReader(f.payload);
            r.u64();
            return r.u8();
        }
    }

    static byte[] getBlob(int puerto, byte[] id) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", puerto), 1000);
            s.setSoTimeout(10000);
            FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
            c.write(FileType.FILE_GET, new WireWriter().u64(2).bytes(id).toBytes());
            Frame f = c.read();
            if (f.type != FileType.FILE_DATA) throw new IOException("FILE_GET respondió el tipo " + f.type);
            WireReader r = new WireReader(f.payload);
            r.u64();
            r.bytes();
            return r.bytes();
        }
    }

    static void launch(Node n, String alg, String run, Path cfg, Path dir) throws IOException {
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        ProcessBuilder pb = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                "mainserver.node.Main", "--config", cfg.toString(), "--id", String.valueOf(n.id), "--algorithm", alg,
                "--run", run, "--data", dir.resolve("data").toString(), "--sin-ventana");
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(dir.resolve("nodo-" + n.id + ".log").toFile()));
        n.proc = pb.start();
    }

    interface Make<T> {
        T make() throws Exception;
    }

    static <T> T retry(Make<T> m) throws Exception {
        Exception last = null;
        for (int i = 0; i < 10; i++) {
            try {
                return m.make();
            } catch (Exception e) {
                last = e;
                Thread.sleep(500);
            }
        }
        throw last;
    }

    interface Cond {
        boolean ok() throws Exception;
    }

    static void waitUntil(Cond c, long ms, String what) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (c.ok()) return;
            Thread.sleep(100);
        }
        throw new AssertionError("no se cumplió a tiempo: " + what);
    }

    static int countActive(List<Node> nodes) {
        int k = 0;
        for (Node n : nodes) {
            State s = state(n);
            if (s != null && s.estado == 1) k++;
        }
        return k;
    }

    static boolean converged(List<Node> nodes) {
        String hash = null;
        long commit = -1;
        for (Node n : nodes) {
            State s = state(n);
            if (s == null) return false;
            if (hash == null) {
                hash = s.hash;
                commit = s.commit;
            } else if (!hash.equals(s.hash) || commit != s.commit) {
                return false;
            }
        }
        return commit > 0;
    }

    static State state(Node n) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", n.clientPort), 500);
            s.setSoTimeout(1000);
            FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
            c.write(MessageType.STATE_REQ, new byte[0]);
            Frame f;
            do {
                f = c.read();
            } while (f.type == MessageType.EVENT);
            WireReader r = new WireReader(f.payload);
            State st = new State();
            st.id = r.u8();
            r.str();
            r.u8();
            r.str();
            st.estado = r.u8();
            st.rol = r.u8();
            st.epoch = r.u64();
            st.round = r.u32();
            st.leader = r.u8();
            st.commit = r.u64();
            st.last = r.u64();
            st.hash = mainserver.T.hex(r.bytes());
            return st;
        } catch (IOException e) {
            return null;
        }
    }

    static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }
}
