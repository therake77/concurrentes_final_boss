import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Prueba de humo del consenso en una PC: 4 procesos MainServer en 127.0.0.1 con puertos libres, entradas propuestas
 * por SUBMIT, caída del líder, reinicio del nodo y comparación del {@code hashHistorial} de los 4 con STATE_REQ.
 * No arranca el subsistema de IA ni las cámaras (el archivo de configuración no trae ai.controller.*).
 *
 * <pre>
 * (cd mainserver-java &amp;&amp; ./build.sh)        una vez: deja las clases en mainserver-java/build/classes
 * java despliegue/HumoUnaPc.java &lt;vr|tendermint|narwhal|hotstuff&gt;      desde la raíz del repositorio
 * </pre>
 *
 * Un solo archivo, solo el JDK; habla las tramas de docs/interfaces.md §1 y §2 a mano ({@code u32 largo | u8 tipo |
 * carga}). Los registros de cada nodo quedan en una carpeta temporal que se imprime al final.
 *
 * <p>Hilos: solo el principal; los procesos hijos escriben su salida a archivo.
 */
public final class HumoUnaPc {
    static final int N = 4;
    static final int STATE_REQ = 0x04, STATE_RESP = 0x05, SUBMIT = 0x13, SUBMIT_OK = 0x14, REDIRECT = 0x12, ERROR = 0x01;
    static final int TIPO_MANUAL_ENTRY = 2;
    static final String CLASES = "mainserver-java/build/classes";

    static final class Nodo {
        final int id, clientes, consenso, archivos;
        Process proc;

        Nodo(int id, int c, int k, int f) {
            this.id = id;
            this.clientes = c;
            this.consenso = k;
            this.archivos = f;
        }
    }

    static final class Estado {
        int id, algoritmo, estado, rol, lider;
        long epoca, ronda, confirmado, ultimo;
        String hash;

        @Override
        public String toString() {
            return "nodo " + id + " estado " + estado + " rol " + rol + " época " + epoca + " ronda " + ronda + " líder "
                    + lider + " confirmado " + confirmado + " último " + ultimo + " hash "
                    + hash.substring(0, Math.min(12, hash.length()));
        }
    }

    // ---------------------------------------------------------------- escenario

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !List.of("vr", "tendermint", "narwhal", "hotstuff").contains(args[0])) {
            System.out.println("uso: java despliegue/HumoUnaPc.java <vr|tendermint|narwhal|hotstuff>   (desde la raíz del repo)");
            System.exit(2);
        }
        String alg = args[0];
        if (!Files.exists(Paths.get(CLASES, "mainserver", "node", "Main.class"))) {
            System.out.println("faltan las clases de MainServer en " + CLASES + ": (cd mainserver-java && ./build.sh)");
            System.exit(2);
        }
        Path dir = Files.createTempDirectory("cc4p1-humo-" + alg);
        String corrida = "humo" + System.currentTimeMillis() % 100000;
        List<Nodo> nodos = new ArrayList<>();
        StringBuilder props = new StringBuilder();
        for (int i = 1; i <= N; i++) {
            Nodo n = new Nodo(i, puertoLibre(), puertoLibre(), puertoLibre());
            nodos.add(n);
            props.append("node.").append(i).append("=127.0.0.1:").append(n.clientes).append(':').append(n.consenso)
                    .append(':').append(n.archivos).append('\n');
        }
        Path cfg = dir.resolve("cluster.properties");
        Files.write(cfg, props.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("clúster " + alg + " en " + dir);
        boolean ok = false;
        Proponente prop = new Proponente(nodos);
        try {
            for (Nodo n : nodos) lanzar(n, alg, corrida, cfg, dir);
            esperar(() -> activos(nodos) == N, 30000, "los 4 nodos activos");
            System.out.println("1) los 4 nodos están activos");

            for (int i = 0; i < 5; i++) prop.proponer("humo " + i, 20000);
            System.out.println("2) 5 entradas confirmadas");

            Nodo lider = null;
            for (Nodo n : nodos) {
                Estado s = estado(n);
                if (s != null && s.rol == 2) lider = n;
            }
            boolean conRol = lider != null;
            if (lider == null) lider = nodos.get(0); // p. ej. Tendermint en reposo no tiene rol 2 fijo
            lider.proc.destroyForcibly().waitFor();
            System.out.println("3) maté al nodo " + lider.id + (conRol ? " (rol 2)" : " (no había rol 2: el primero)"));

            for (int i = 5; i < 10; i++) prop.proponer("humo " + i, 30000);
            System.out.println("4) siguen confirmando sin el nodo " + lider.id);

            lanzar(lider, alg, corrida, cfg, dir);
            for (int i = 10; i < 13; i++) prop.proponer("humo " + i, 30000);
            esperar(() -> convergen(nodos), 30000, "los 4 nodos con el mismo hashHistorial");
            System.out.println("5) relancé al nodo " + lider.id + "; los 4 coinciden:");
            for (Nodo n : nodos) System.out.println("   " + estado(n));
            ok = true;
        } catch (Throwable t) {
            System.out.println("FALLA: " + t);
            for (Nodo n : nodos) {
                Estado s = n.proc != null && n.proc.isAlive() ? estado(n) : null;
                System.out.println("   nodo " + n.id + ": " + (s == null ? "sin respuesta" : s.toString()));
            }
        } finally {
            prop.cerrar();
            for (Nodo n : nodos) if (n.proc != null) n.proc.destroyForcibly();
        }
        System.out.println("salidas de los nodos en " + dir);
        System.out.println(ok ? "OK " + alg : "FALLA " + alg);
        System.exit(ok ? 0 : 1);
    }

    // ---------------------------------------------------------------- procesos

    static void lanzar(Nodo n, String alg, String corrida, Path cfg, Path dir) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        cmd.addAll(List.of("-cp", CLASES, "mainserver.node.Main", "--config", cfg.toString(), "--id", String.valueOf(n.id),
                "--algorithm", alg, "--run", corrida, "--data", dir.resolve("datos").toString(), "--sin-ventana"));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(dir.resolve("nodo-" + n.id + ".log").toFile()));
        n.proc = pb.start();
    }

    interface Cond {
        boolean ok() throws Exception;
    }

    static void esperar(Cond c, long ms, String que) throws Exception {
        long fin = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < fin) {
            if (c.ok()) return;
            Thread.sleep(100);
        }
        throw new AssertionError("no se cumplió a tiempo: " + que);
    }

    static int activos(List<Nodo> nodos) {
        int k = 0;
        for (Nodo n : nodos) {
            Estado s = estado(n);
            if (s != null && s.estado == 1) k++;
        }
        return k;
    }

    static boolean convergen(List<Nodo> nodos) {
        String hash = null;
        long confirmado = -1;
        for (Nodo n : nodos) {
            Estado s = estado(n);
            if (s == null) return false;
            if (hash == null) {
                hash = s.hash;
                confirmado = s.confirmado;
            } else if (!hash.equals(s.hash) || confirmado != s.confirmado) {
                return false;
            }
        }
        return confirmado > 0;
    }

    static int puertoLibre() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    // ---------------------------------------------------------------- tramas

    static void escribir(DataOutputStream out, int tipo, byte[] carga) throws IOException {
        out.writeInt(carga.length + 1);
        out.writeByte(tipo);
        out.write(carga);
        out.flush();
    }

    /** STATE_REQ / STATE_RESP (interfaces.md §1.2 = protocolo de Dog §3.3); null si el nodo no responde. */
    static Estado estado(Nodo n) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", n.clientes), 500);
            s.setSoTimeout(1000);
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            DataInputStream in = new DataInputStream(s.getInputStream());
            escribir(out, STATE_REQ, new byte[0]);
            for (;;) {
                int largo = in.readInt();
                int tipo = in.readUnsignedByte();
                byte[] carga = new byte[largo - 1];
                in.readFully(carga);
                if (tipo != STATE_RESP) continue;
                DataInputStream r = new DataInputStream(new java.io.ByteArrayInputStream(carga));
                Estado st = new Estado();
                st.id = r.readUnsignedByte();
                str(r); // lenguaje
                st.algoritmo = r.readUnsignedByte();
                str(r); // corrida
                st.estado = r.readUnsignedByte();
                st.rol = r.readUnsignedByte();
                st.epoca = r.readLong();
                st.ronda = r.readInt() & 0xFFFFFFFFL;
                st.lider = r.readUnsignedByte();
                st.confirmado = r.readLong();
                st.ultimo = r.readLong();
                byte[] h = new byte[r.readInt()];
                r.readFully(h);
                StringBuilder sb = new StringBuilder();
                for (byte b : h) sb.append(String.format("%02x", b));
                st.hash = sb.toString();
                return st;
            }
        } catch (IOException e) {
            return null;
        }
    }

    static String str(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readUnsignedShort()];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    static void str(DataOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeShort(b.length);
        out.write(b);
    }

    // ---------------------------------------------------------------- cliente mínimo

    /**
     * Propone entradas MANUAL_ENTRY por SUBMIT (interfaces.md §2.2). Sigue los REDIRECT y cambia de nodo si el actual
     * no responde o contesta ERROR. Un reintento repite exactamente la misma entrada (idempotencia por origen+seq).
     */
    static final class Proponente {
        private final List<Nodo> nodos;
        private final String origen;
        private long seq, reqId;
        private int actual;
        private Socket socket;
        private DataInputStream in;
        private DataOutputStream out;

        Proponente(List<Nodo> nodos) {
            this.nodos = nodos;
            byte[] r = new byte[4];
            new SecureRandom().nextBytes(r);
            StringBuilder hex = new StringBuilder();
            for (byte b : r) hex.append(String.format("%02x", b));
            this.origen = "admin-" + hex + "-" + System.currentTimeMillis();
        }

        long proponer(String texto, long plazoMs) throws IOException {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream sobre = new DataOutputStream(bo);
            sobre.writeByte(TIPO_MANUAL_ENTRY);
            str(sobre, origen);
            sobre.writeLong(++seq);
            str(sobre, texto);
            byte[] entrada = bo.toByteArray();
            long fin = System.currentTimeMillis() + plazoMs;
            IOException ultimo = null;
            while (System.currentTimeMillis() < fin) {
                Nodo n = nodos.get(actual % nodos.size());
                try {
                    if (socket == null) conectar(n);
                    long req = ++reqId;
                    ByteArrayOutputStream pb = new ByteArrayOutputStream();
                    DataOutputStream carga = new DataOutputStream(pb);
                    carga.writeLong(req);
                    carga.writeInt(entrada.length);
                    carga.write(entrada);
                    escribir(out, SUBMIT, pb.toByteArray());
                    for (;;) {
                        int largo = in.readInt();
                        int tipo = in.readUnsignedByte();
                        byte[] c = new byte[largo - 1];
                        in.readFully(c);
                        DataInputStream l = new DataInputStream(new java.io.ByteArrayInputStream(c));
                        if (tipo == SUBMIT_OK) {
                            if (l.readLong() != req) continue;
                            return l.readLong();
                        }
                        if (tipo == REDIRECT) {
                            int id = l.readUnsignedByte();
                            cerrarConexion();
                            actual = indiceDe(id) >= 0 ? indiceDe(id) : actual + 1;
                            break;
                        }
                        if (tipo == ERROR) {
                            int codigo = l.readUnsignedShort();
                            cerrarConexion();
                            actual++;
                            ultimo = new IOException("ERROR " + codigo + " del nodo " + n.id);
                            pausa(100);
                            break;
                        }
                        // EVENT u otras tramas: se ignoran
                    }
                } catch (IOException e) {
                    cerrarConexion();
                    actual++;
                    ultimo = e;
                    pausa(100);
                }
            }
            throw new IOException("no se confirmó la entrada " + seq + " en " + plazoMs + " ms"
                    + (ultimo == null ? "" : ": " + ultimo.getMessage()));
        }

        private void conectar(Nodo n) throws IOException {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress("127.0.0.1", n.clientes), 500);
                s.setSoTimeout(3000);
                s.setTcpNoDelay(true);
                in = new DataInputStream(s.getInputStream());
                out = new DataOutputStream(s.getOutputStream());
                socket = s;
            } catch (IOException e) {
                s.close();
                throw e;
            }
        }

        private int indiceDe(int id) {
            for (int i = 0; i < nodos.size(); i++) if (nodos.get(i).id == id) return i;
            return -1;
        }

        private static void pausa(long ms) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void cerrarConexion() {
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignorado) {
                    // nada
                }
            }
            socket = null;
        }

        void cerrar() {
            cerrarConexion();
        }
    }
}
