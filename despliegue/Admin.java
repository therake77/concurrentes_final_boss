import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Cliente de administración (papel 4 de interfaces.md §2): registra cámaras y activa modelos, que ningún otro
 * cliente hace. Habla con cualquier MainServer del clúster por su puerto de clientes, sigue los REDIRECT y cambia de
 * nodo si el actual no responde o contesta ERROR 5.
 *
 * <pre>
 * java despliegue/Admin.java [--config f] estado
 * java despliegue/Admin.java [--config f] catalogo
 * java despliegue/Admin.java [--config f] camara-agregar &lt;número&gt; &lt;nombre&gt; &lt;url&gt;
 * java despliegue/Admin.java [--config f] camara-quitar &lt;número&gt;
 * java despliegue/Admin.java [--config f] modelo &lt;detector|embeddings&gt; &lt;sha256 | archivo.cubw&gt;
 * </pre>
 *
 * <ul>
 *   <li>{@code --config}: el cluster.properties de los nodos (por omisión {@code config/lan/cluster.properties}); se
 *       leen las claves {@code node.<id>=host:clientes:consenso:archivos}.</li>
 *   <li>{@code camara-agregar}/{@code camara-quitar}: {@code SUBMIT} de {@code CAMERA_ADD}/{@code CAMERA_REMOVE}
 *       (maquina-estados.md §2.6 y §2.7). La URL es la que el MainServer dueño de la cámara pedirá (D-12, D-28):
 *       {@code http://<ip>:<puerto>/video} (MJPEG) o {@code /shot.jpg} (JPEG).</li>
 *   <li>{@code modelo}: {@code MODEL_ACTIVATE} (§2.6) de un modelo ya importado en los AIController
 *       ({@code aicontroller importar}). Con un archivo, el SHA-256 se calcula de él.</li>
 * </ul>
 *
 * Un solo archivo, solo el JDK; tramas de docs/interfaces.md §1 escritas a mano. Sale con 0 si la orden tuvo efecto.
 *
 * <p>Hilos: solo el principal.
 */
public final class Admin {
    static final int ERROR = 0x01, STATE_REQ = 0x04, STATE_RESP = 0x05, REDIRECT = 0x12, SUBMIT = 0x13,
            SUBMIT_OK = 0x14, MODEL_ACTIVATE = 0x1C, MODEL_ACTIVATE_OK = 0x1D, CATALOG_REQ = 0x1E, CATALOG = 0x1F;
    static final int CAMERA_ADD = 6, CAMERA_REMOVE = 7;

    record Nodo(int id, String host, int clientes) {}

    record Respuesta(int tipo, byte[] carga) {
        DataInputStream lector() {
            return new DataInputStream(new ByteArrayInputStream(carga));
        }
    }

    /** Resultado definitivo de un nodo (ERROR distinto de 5): no se reintenta en otro. */
    static final class Rechazo extends Exception {
        final int codigo;

        Rechazo(int codigo, String mensaje) {
            super(mensaje);
            this.codigo = codigo;
        }
    }

    public static void main(String[] args) throws Exception {
        List<String> a = new ArrayList<>(List.of(args));
        String config = "config/lan/cluster.properties";
        int i = a.indexOf("--config");
        if (i >= 0) {
            if (i + 1 >= a.size()) uso();
            config = a.get(i + 1);
            a.remove(i + 1);
            a.remove(i);
        }
        if (a.isEmpty()) uso();
        List<Nodo> nodos = leerNodos(Paths.get(config));
        String orden = a.get(0);
        try {
            switch (orden) {
                case "estado" -> {
                    sinArgs(a, 1);
                    estado(nodos);
                }
                case "catalogo" -> {
                    sinArgs(a, 1);
                    catalogo(nodos);
                }
                case "camara-agregar" -> {
                    sinArgs(a, 4);
                    int cam = numeroCamara(a.get(1));
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    DataOutputStream c = new DataOutputStream(b);
                    c.writeShort(cam);
                    str(c, a.get(3));
                    str(c, a.get(2));
                    long idx = proponer(nodos, CAMERA_ADD, b.toByteArray());
                    System.out.println("cámara " + cam + " registrada en el índice " + idx);
                }
                case "camara-quitar" -> {
                    sinArgs(a, 2);
                    int cam = numeroCamara(a.get(1));
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    new DataOutputStream(b).writeShort(cam);
                    long idx = proponer(nodos, CAMERA_REMOVE, b.toByteArray());
                    System.out.println("cámara " + cam + " quitada en el índice " + idx);
                }
                case "modelo" -> {
                    sinArgs(a, 3);
                    int tipo = switch (a.get(1)) {
                        case "detector", "1" -> 1;
                        case "embeddings", "2" -> 2;
                        default -> {
                            uso();
                            yield 0;
                        }
                    };
                    byte[] sha = sha(a.get(2));
                    activar(nodos, tipo, sha);
                }
                default -> uso();
            }
        } catch (Rechazo r) {
            System.out.println("rechazado: ERROR " + r.codigo + " " + explicar(r.codigo) + (r.getMessage().isEmpty() ? ""
                    : " (" + r.getMessage() + ")"));
            System.exit(1);
        } catch (IOException e) {
            System.out.println("falla: " + e.getMessage());
            System.exit(1);
        }
    }

    static void uso() {
        System.out.println("""
                uso: java despliegue/Admin.java [--config cluster.properties] <orden>
                  estado                                         STATE_REQ a cada nodo
                  catalogo                                       personas, cámaras y versiones de los modelos
                  camara-agregar <número> <nombre> <url>          CAMERA_ADD (url http://ip:puerto/video o /shot.jpg)
                  camara-quitar <número>                         CAMERA_REMOVE
                  modelo <detector|embeddings> <sha256|archivo>  MODEL_ACTIVATE de un modelo ya importado en los AIController""");
        System.exit(2);
    }

    static void sinArgs(List<String> a, int n) {
        if (a.size() != n) uso();
    }

    static int numeroCamara(String s) {
        try {
            int n = Integer.parseInt(s);
            if (n >= 1 && n <= 65535) return n;
        } catch (NumberFormatException ignorado) {
            // cae al mensaje
        }
        System.out.println("el número de cámara va de 1 a 65535: «" + s + "»");
        System.exit(2);
        return 0;
    }

    static byte[] sha(String s) throws Exception {
        if (s.matches("(?i)[0-9a-f]{64}")) {
            byte[] b = new byte[32];
            for (int i = 0; i < 32; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
            return b;
        }
        Path p = Paths.get(s);
        if (!Files.isRegularFile(p)) {
            System.out.println("ni SHA-256 (64 hex) ni archivo: «" + s + "»");
            System.exit(2);
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0;) md.update(buf, 0, n);
        }
        return md.digest();
    }

    static String explicar(int codigo) {
        return switch (codigo) {
            case 1 -> "petición mal formada";
            case 10 -> "el modelo no está en ningún AIController (falta aicontroller importar)";
            case 12 -> "tipo de entrada no permitido a clientes";
            case 23 -> "subsistema de IA no disponible";
            case 30 -> "MAL_FORMADA";
            case 31 -> "valor fuera de rango";
            case 32 -> "ya existe (cámara ya registrada o modelo ya vigente)";
            case 33 -> "no existe (cámara no registrada)";
            case 34 -> "VERSIÓN_OBSOLETA";
            case 35 -> "GALERÍA_DESACTUALIZADA";
            case 99 -> "interno";
            default -> "";
        };
    }

    // ---------------------------------------------------------------- órdenes

    static void estado(List<Nodo> nodos) {
        String[] alg = {"?", "raft", "vr", "tendermint", "narwhal", "hotstuff"};
        for (Nodo n : nodos) {
            try (Conexion c = new Conexion(n.host, n.clientes)) {
                c.enviar(STATE_REQ, new byte[0]);
                DataInputStream r = c.esperar(STATE_RESP, 0).lector();
                int id = r.readUnsignedByte();
                str(r); // lenguaje
                int a = r.readUnsignedByte();
                String corrida = str(r);
                int est = r.readUnsignedByte(), rol = r.readUnsignedByte();
                long epoca = r.readLong();
                r.readInt(); // ronda
                int lider = r.readUnsignedByte();
                long confirmado = r.readLong();
                r.readLong(); // último
                byte[] h = new byte[r.readInt()];
                r.readFully(h);
                System.out.printf("nodo %d  %s  corrida %s  %s  rol %d  época %d  líder %d  confirmado %d  hash %s%n", id,
                        a < alg.length ? alg[a] : "?", corrida, est == 1 ? "activo" : "arrancando", rol, epoca, lider,
                        confirmado, hex(h).substring(0, 12));
            } catch (IOException | Rechazo e) {
                System.out.println("nodo " + n.id + "  sin respuesta (" + n.host + ":" + n.clientes + ")");
            }
        }
    }

    static void catalogo(List<Nodo> nodos) throws Exception {
        DataInputStream r = pedir(nodos, CATALOG_REQ, new byte[0], CATALOG, 5000).lector();
        long idx = r.readLong();
        long vEmb = r.readInt() & 0xFFFFFFFFL, vDet = r.readInt() & 0xFFFFFFFFL;
        System.out.println("estado al índice " + idx + ": embeddings v" + vEmb + ", detector v" + vDet);
        int np = r.readUnsignedShort();
        System.out.println(np + " personas");
        for (int i = 0; i < np; i++) System.out.println("  " + (r.readInt() & 0xFFFFFFFFL) + "  " + str(r));
        int nc = r.readUnsignedShort();
        System.out.println(nc + " cámaras");
        for (int i = 0; i < nc; i++) {
            int cam = r.readUnsignedShort();
            String nombre = str(r), url = str(r);
            System.out.println("  " + cam + "  " + nombre + "  " + url);
        }
    }

    static void activar(List<Nodo> nodos, int tipo, byte[] sha) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream c = new DataOutputStream(b);
        c.writeByte(tipo);
        bytes(c, sha);
        // Con embeddings el nodo recalcula la galería antes de proponer (interfaces.md §2.6): puede tardar.
        DataInputStream r = pedir(nodos, MODEL_ACTIVATE, b.toByteArray(), MODEL_ACTIVATE_OK, 120000).lector();
        long idx = r.readLong();
        long version = r.readInt() & 0xFFFFFFFFL;
        System.out.println((tipo == 1 ? "detector" : "embeddings") + " " + hex(sha) + " activo: versión " + version
                + ", índice " + idx);
    }

    /** SUBMIT de una entrada con origen admin-…; devuelve el índice confirmado. */
    static long proponer(List<Nodo> nodos, int tipoEntrada, byte[] cuerpo) throws Exception {
        byte[] r = new byte[4];
        new SecureRandom().nextBytes(r);
        String origen = "admin-" + hex(r) + "-" + System.currentTimeMillis();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        DataOutputStream sobre = new DataOutputStream(bo);
        sobre.writeByte(tipoEntrada);
        str(sobre, origen);
        sobre.writeLong(1);
        sobre.write(cuerpo);
        ByteArrayOutputStream pb = new ByteArrayOutputStream();
        bytes(new DataOutputStream(pb), bo.toByteArray());
        // Un reintento repite exactamente la misma entrada: la clave origen+seq evita aplicarla dos veces.
        return pedir(nodos, SUBMIT, pb.toByteArray(), SUBMIT_OK, 20000).lector().readLong();
    }

    // ---------------------------------------------------------------- petición con failover

    /**
     * Envía {@code tipo} con un reqId delante de {@code resto} y espera {@code esperado} con el mismo reqId. Sigue
     * REDIRECT; ante ERROR 5 o un nodo caído prueba el siguiente; otro ERROR es definitivo ({@link Rechazo}). La carga
     * devuelta empieza después del reqId.
     */
    static Respuesta pedir(List<Nodo> nodos, int tipo, byte[] resto, int esperado, long plazoMs) throws Exception {
        long fin = System.currentTimeMillis() + plazoMs;
        String host = nodos.get(0).host;
        int puerto = nodos.get(0).clientes, siguiente = 1;
        long reqId = 0;
        IOException ultimo = null;
        while (System.currentTimeMillis() < fin) {
            try (Conexion c = new Conexion(host, puerto)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream d = new DataOutputStream(b);
                d.writeLong(++reqId);
                d.write(resto);
                c.socket.setSoTimeout((int) Math.max(1000, fin - System.currentTimeMillis()));
                c.enviar(tipo, b.toByteArray());
                Respuesta resp = c.esperar(esperado, reqId);
                if (resp.tipo == REDIRECT) {
                    DataInputStream l = resp.lector();
                    l.readUnsignedByte();
                    host = str(l);
                    puerto = l.readUnsignedShort();
                    continue;
                }
                return resp;
            } catch (Rechazo r) {
                if (r.codigo != 5) throw r;
                ultimo = new IOException("ERROR 5 (sin quórum o líder desconocido)");
            } catch (IOException e) {
                ultimo = new IOException(host + ":" + puerto + ": " + e.getMessage());
            }
            Nodo n = nodos.get(siguiente++ % nodos.size());
            host = n.host;
            puerto = n.clientes;
            Thread.sleep(200);
        }
        throw new IOException("sin respuesta en " + plazoMs + " ms" + (ultimo == null ? "" : "; último: " + ultimo.getMessage()));
    }

    static final class Conexion implements AutoCloseable {
        final Socket socket = new Socket();
        final DataInputStream in;
        final DataOutputStream out;

        Conexion(String host, int puerto) throws IOException {
            try {
                socket.connect(new InetSocketAddress(host, puerto), 1000);
                socket.setSoTimeout(3000);
                socket.setTcpNoDelay(true);
                in = new DataInputStream(socket.getInputStream());
                out = new DataOutputStream(socket.getOutputStream());
            } catch (IOException e) {
                socket.close();
                throw e;
            }
        }

        void enviar(int tipo, byte[] carga) throws IOException {
            out.writeInt(carga.length + 1);
            out.writeByte(tipo);
            out.write(carga);
            out.flush();
        }

        /**
         * Lee tramas hasta {@code esperado} (con ese reqId, salvo STATE_RESP) o un REDIRECT; un ERROR con el reqId
         * lanza {@link Rechazo}. Otras tramas (EVENT, …) se ignoran.
         */
        Respuesta esperar(int esperado, long reqId) throws IOException, Rechazo {
            for (;;) {
                int largo = in.readInt();
                if (largo < 1 || largo > (1 << 20) + 1) throw new IOException("trama de largo " + largo);
                int tipo = in.readUnsignedByte();
                byte[] c = new byte[largo - 1];
                in.readFully(c);
                DataInputStream l = new DataInputStream(new ByteArrayInputStream(c));
                if (tipo == ERROR) {
                    int codigo = l.readUnsignedShort();
                    long req = l.readLong();
                    if (req == reqId || req == 0) throw new Rechazo(codigo, str(l));
                } else if (tipo == REDIRECT) {
                    return new Respuesta(REDIRECT, c);
                } else if (tipo == esperado && tipo == STATE_RESP) {
                    return new Respuesta(tipo, c);
                } else if (tipo == esperado && l.readLong() == reqId) {
                    byte[] resto = new byte[c.length - 8];
                    System.arraycopy(c, 8, resto, 0, resto.length);
                    return new Respuesta(tipo, resto);
                }
            }
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignorado) {
                // nada
            }
        }
    }

    // ---------------------------------------------------------------- configuración y tramas

    static List<Nodo> leerNodos(Path archivo) throws IOException {
        if (!Files.isRegularFile(archivo)) {
            System.out.println("no existe el archivo de configuración " + archivo + " (usar --config)");
            System.exit(2);
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(archivo)) {
            p.load(in);
        }
        TreeMap<Integer, Nodo> m = new TreeMap<>();
        for (String k : p.stringPropertyNames()) {
            if (!k.matches("node\\.\\d+")) continue;
            int id = Integer.parseInt(k.substring(5));
            String[] v = p.getProperty(k).trim().split(":");
            if (v.length < 2 || v[0].contains("X")) {
                System.out.println(archivo + ": " + k + " no tiene host:puerto válidos (" + p.getProperty(k) + ")");
                System.exit(2);
            }
            m.put(id, new Nodo(id, v[0], Integer.parseInt(v[1])));
        }
        if (m.isEmpty()) {
            System.out.println(archivo + " no tiene claves node.<id>");
            System.exit(2);
        }
        return new ArrayList<>(m.values());
    }

    static String str(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readUnsignedShort()];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    static void str(DataOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length > 65535) throw new IOException("texto demasiado largo");
        out.writeShort(b.length);
        out.write(b);
    }

    static void bytes(DataOutputStream out, byte[] b) throws IOException {
        out.writeInt(b.length);
        out.write(b);
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
