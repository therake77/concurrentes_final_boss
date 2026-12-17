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
 * java despliegue/Admin.java [--config f] alta &lt;nombre&gt; &lt;foto.jpg&gt;...
 * java despliegue/Admin.java [--config f] alta &lt;nombre&gt; --camara http://ip:puerto [--fotos n] [--intervalo s]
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
 *   <li>{@code alta}: alta de una persona (§2.5, papel 3): {@code FILE_PUT} de cada foto al puerto de archivos y
 *       {@code ENROLL} (3 a 10 fotos, cada una con una sola cara). Con {@code --camara} toma las fotos de
 *       {@code /shot.jpg} de una cámara de camara-web-cpp (por omisión 8 fotos, una cada 2 s: hay que moverse entre
 *       una y otra, porque las fotos de alta tienen que ser variadas) y las guarda en {@code alta-<nombre>/}.</li>
 * </ul>
 *
 * Un solo archivo, solo el JDK; tramas de docs/interfaces.md §1 escritas a mano. Sale con 0 si la orden tuvo efecto.
 *
 * <p>Hilos: solo el principal.
 */
public final class Admin {
    static final int ERROR = 0x01, STATE_REQ = 0x04, STATE_RESP = 0x05, REDIRECT = 0x12, SUBMIT = 0x13,
            SUBMIT_OK = 0x14, ENROLL = 0x1A, ENROLL_OK = 0x1B, FILE_PUT = 0x70, FILE_PUT_OK = 0x71, MODEL_ACTIVATE = 0x1C, MODEL_ACTIVATE_OK = 0x1D, CATALOG_REQ = 0x1E, CATALOG = 0x1F;
    static final int CAMERA_ADD = 6, CAMERA_REMOVE = 7;

    record Nodo(int id, String host, int clientes, int archivos) {}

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
                case "alta" -> alta(nodos, a);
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
                  modelo <detector|embeddings> <sha256|archivo>  MODEL_ACTIVATE de un modelo ya importado en los AIController
                  alta <nombre> <foto.jpg>...                    ENROLL con 3 a 10 fotos (una sola cara en cada una)
                  alta <nombre> --camara http://ip:puerto [--fotos 8] [--intervalo 2]
                                                                 toma las fotos de /shot.jpg de la cámara y hace el alta""");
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

    // ---------------------------------------------------------------- alta de una persona

    static void alta(List<Nodo> nodos, List<String> a) throws Exception {
        if (a.size() < 3) uso();
        String nombre = a.get(1);
        List<byte[]> fotos = new ArrayList<>();
        if (a.get(2).equals("--camara")) {
            if (a.size() < 4) uso();
            String url = a.get(3);
            int n = 8;
            double intervalo = 2;
            for (int k = 4; k + 1 < a.size(); k += 2) {
                switch (a.get(k)) {
                    case "--fotos" -> n = Integer.parseInt(a.get(k + 1));
                    case "--intervalo" -> intervalo = Double.parseDouble(a.get(k + 1));
                    default -> uso();
                }
            }
            if (n < 3 || n > 10) throw new IOException("--fotos va de 3 a 10");
            Path dir = Files.createDirectories(Paths.get("alta-" + nombre.replaceAll("[^A-Za-z0-9._-]", "_")));
            System.out.println("tomando " + n + " fotos de " + url + ", una cada " + intervalo
                    + " s: mirar a la cámara y cambiar de ángulo y distancia entre una y otra");
            for (int k = 1; k <= n; k++) {
                if (k > 1) Thread.sleep((long) (intervalo * 1000));
                byte[] jpg = foto(url);
                Files.write(dir.resolve("foto" + k + ".jpg"), jpg);
                System.out.println("  foto " + k + "/" + n + " (" + jpg.length / 1024 + " KB)");
                fotos.add(jpg);
            }
            System.out.println("fotos guardadas en " + dir.toAbsolutePath());
        } else {
            for (String f : a.subList(2, a.size())) fotos.add(Files.readAllBytes(Paths.get(f)));
        }
        if (fotos.size() < 3 || fotos.size() > 10) throw new IOException("el alta lleva de 3 a 10 fotos");

        List<byte[]> shas = new ArrayList<>();
        for (int k = 0; k < fotos.size(); k++) {
            byte[] d = fotos.get(k);
            if (d.length > 262_144) throw new IOException("la foto " + (k + 1) + " pasa de 256 KiB");
            byte[] sha = MessageDigest.getInstance("SHA-256").digest(d);
            subir(nodos, sha, d);
            shas.add(sha);
        }
        // Una foto sin rostro (ERROR 20) o con varios (21) se descarta y se repite con las demás, si quedan 3.
        List<Integer> numeros = new ArrayList<>();
        for (int k = 1; k <= shas.size(); k++) numeros.add(k);
        for (;;) {
            byte[] r = new byte[4];
            new SecureRandom().nextBytes(r);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream c = new DataOutputStream(b);
            str(c, "admin-alta-" + hex(r) + "-" + System.currentTimeMillis());
            c.writeLong(1);
            str(c, nombre);
            c.writeShort(shas.size());
            for (byte[] s : shas) bytes(c, s);
            try {
                // El nodo calcula los embeddings de cada foto antes de proponer: plazo largo.
                DataInputStream l = pedir(nodos, ENROLL, b.toByteArray(), ENROLL_OK, 120000).lector();
                long idx = l.readLong();
                long persona = l.readInt() & 0xFFFFFFFFL;
                System.out.println(nombre + " dado de alta con " + shas.size() + " fotos: persona " + persona
                        + ", índice " + idx);
                return;
            } catch (Rechazo e) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("foto (\\d+)").matcher(e.getMessage());
                if ((e.codigo != 20 && e.codigo != 21) || !m.find()) throw e;
                int k = Integer.parseInt(m.group(1)) - 1;
                if (k < 0 || k >= shas.size()) throw e;
                System.out.println("  se descarta la foto " + numeros.get(k) + ": " + e.getMessage());
                shas.remove(k);
                numeros.remove(k);
                if (shas.size() < 3) throw new IOException("quedan menos de 3 fotos con una sola cara: repetir el alta");
            }
        }
    }

    /** FILE_PUT al puerto de archivos del primer nodo que lo acepte (el almacén replica por quórum). */
    static void subir(List<Nodo> nodos, byte[] sha, byte[] datos) throws Exception {
        IOException ultimo = null;
        for (Nodo n : nodos) {
            if (n.archivos == 0) continue;
            try (Conexion c = new Conexion(n.host, n.archivos)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream d = new DataOutputStream(b);
                d.writeLong(1);
                bytes(d, sha);
                bytes(d, datos);
                c.socket.setSoTimeout(10000);
                c.enviar(FILE_PUT, b.toByteArray());
                c.esperar(FILE_PUT_OK, 1);
                return;
            } catch (Rechazo e) {
                ultimo = new IOException("nodo " + n.id + ": ERROR " + e.codigo + " " + e.getMessage());
            } catch (IOException e) {
                ultimo = new IOException("nodo " + n.id + ": " + e.getMessage());
            }
        }
        throw new IOException("ningún nodo guardó la foto" + (ultimo == null ? "" : "; último: " + ultimo.getMessage()));
    }

    /** GET de {@code <url>/shot.jpg} escrito a mano sobre un socket (HTTP/1.0, sin bibliotecas de HTTP). */
    static byte[] foto(String url) throws IOException {
        String u = url.replaceFirst("^http://", "");
        int barra = u.indexOf('/');
        String hp = barra < 0 ? u : u.substring(0, barra);
        int dp = hp.lastIndexOf(':');
        String host = dp < 0 ? hp : hp.substring(0, dp);
        int puerto = dp < 0 ? 80 : Integer.parseInt(hp.substring(dp + 1));
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, puerto), 2000);
            s.setSoTimeout(5000);
            s.getOutputStream().write(("GET /shot.jpg HTTP/1.0\r\nHost: " + hp + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            byte[] todo = s.getInputStream().readAllBytes();
            int fin = -1;
            for (int k = 0; k + 3 < todo.length; k++) {
                if (todo[k] == '\r' && todo[k + 1] == '\n' && todo[k + 2] == '\r' && todo[k + 3] == '\n') {
                    fin = k + 4;
                    break;
                }
            }
            String cab = fin < 0 ? "" : new String(todo, 0, fin, StandardCharsets.ISO_8859_1);
            if (fin < 0 || !cab.matches("(?s)HTTP/1\\.[01] 200.*")) {
                throw new IOException("la cámara no devolvió una foto: " + cab.lines().findFirst().orElse("(vacío)"));
            }
            byte[] jpg = new byte[todo.length - fin];
            System.arraycopy(todo, fin, jpg, 0, jpg.length);
            return jpg;
        }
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
            m.put(id, new Nodo(id, v[0], Integer.parseInt(v[1]), v.length >= 4 ? Integer.parseInt(v[3]) : 0));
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
