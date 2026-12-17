package vigia.nucleo;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Servidor HTTP de la cámara del celular (D-28): el celular hace de cámara IP del sistema, con el mismo contrato que
 * {@code camara-web-cpp}. HTTP/1.0 escrito a mano sobre {@code java.net}, una petición por conexión:
 * <ul>
 * <li>{@code GET /video}: {@code multipart/x-mixed-replace; boundary=frame} (MJPEG); cada parte es el último frame
 * publicado en {@link UltimoFrame}. Sin frames nuevos no se envía nada (el lector de MainServer tiene su plazo).
 * <li>{@code GET /shot.jpg}: {@code image/jpeg} con el último frame; espera hasta {@link #ESPERA_INSTANTANEA_MS} a
 * que haya uno y, si no, {@code 503} con {@code sin frames: <estado>}.
 * <li>{@code GET /}: texto con el estado, los frames publicados, los clientes conectados y las rutas.
 * </ul>
 * Otra ruta: 404; otro método: 405; línea de pedido inválida: 400; más de {@link #MAX_CLIENTES} conexiones a la vez:
 * 503 {@code demasiados clientes}. La consulta ({@code ?…}, {@code #…}) no cuenta en la ruta.
 *
 * <p>Un cliente lento no frena a los demás ni a la captura: cuando termina de enviar una parte toma el frame más
 * reciente y se salta los intermedios. <b>Plazos:</b> {@link #PLAZO_CABECERA_MS} para recibir la cabecera completa
 * del pedido, que no pasa de {@link #MAX_CABECERA} bytes (si no, se cierra sin responder); y una escritura que no
 * avanza en {@link #PLAZO_ESCRITURA_MS} cierra la conexión (es el {@code SO_SNDTIMEO} de {@code camara-web-cpp}, que
 * {@code java.net} no expone). {@code TCP_NODELAY} en cada conexión.
 *
 * <p><b>Hilos</b> (todos daemon): {@code camara-http} acepta conexiones, responde el 503 a las que sobran y, cada
 * segundo como mucho, cierra las conexiones cuya escritura lleva más del plazo sin avanzar; {@code camara-cliente-N}
 * atiende una conexión, uno por conexión y a lo más {@link #MAX_CLIENTES} a la vez. <b>Candados:</b> el monitor de
 * {@code abiertas} protege el conjunto de conexiones abiertas y el paso a {@code cerrado} (que además es
 * {@code volatile} para leerlo sin candado); las esperas de frames usan el de {@link UltimoFrame}. El instante en que
 * empezó la escritura en curso de cada conexión es {@code volatile}: lo escribe su hilo y lo lee {@code camara-http}.
 * Ningún hilo escribe en un socket con un candado tomado.
 *
 * <p>{@link #close()} cierra el socket de escucha y los de todas las conexiones, lo que desbloquea a los hilos que
 * leen o escriben (también a los atascados con un cliente que no lee), e interrumpe a los que esperan un frame; no
 * espera a que terminen. Una instancia se inicia una sola vez: para volver a escuchar se crea otra.
 */
public final class ServidorCamara implements Closeable {
    public static final int PUERTO_POR_OMISION = 8081;
    public static final int MAX_CLIENTES = 16;
    /** Lo que {@code /shot.jpg} espera a que haya un frame antes de responder 503. */
    public static final int ESPERA_INSTANTANEA_MS = 3000;
    /** Para recibir la cabecera completa del pedido. */
    public static final int PLAZO_CABECERA_MS = 5000;
    /** Una escritura que no avanza en este tiempo (cliente que no lee) cierra la conexión. */
    public static final int PLAZO_ESCRITURA_MS = 5000;
    /** Cabecera del pedido más larga que se acepta. */
    public static final int MAX_CABECERA = 16 * 1024;

    /** {@code /video} sin frames nuevos vuelve a esperar tras este tiempo (y mira si el cliente se fue). */
    private static final int ESPERA_VIDEO_MS = 1000;
    /** Las escrituras se parten en trozos de este tamaño; el plazo de escritura cuenta por trozo. */
    private static final int TROZO = 16 * 1024;
    private static final byte[] CRLF = {'\r', '\n'};

    /**
     * Prefijos de nombres de interfaz que otras PCs de la red local no alcanzan: puentes virtuales de Docker y libvirt
     * ({@code docker}, {@code br-}, {@code veth}, {@code virbr}, como {@code camara-web-cpp}); datos móviles de
     * Android ({@code rmnet} de Qualcomm, {@code ccmni} de MediaTek, y {@code v4-} y {@code clat}, la IPv4 traducida
     * de 464XLAT sobre datos móviles); interfaces de relleno ({@code dummy}) y túneles de VPN ({@code tun}).
     */
    private static final String[] INTERFACES_DESCARTADAS = {
        "docker", "br-", "veth", "virbr", "rmnet", "ccmni", "v4-", "clat", "dummy", "tun"
    };

    private final UltimoFrame ultimo;
    private final int esperaInstantaneaMs;
    private final int plazoCabeceraMs;
    private final long plazoEscrituraNs;
    private final long revisionNs;

    private final Set<Conexion> abiertas = new HashSet<>(); // su monitor también protege el paso a cerrado
    private volatile boolean cerrado;
    private volatile ServerSocket escucha;
    private int hilosCreados; // solo lo usa camara-http

    /** Una conexión aceptada y su hilo. */
    private static final class Conexion {
        final Socket socket;
        Thread hilo; // se fija antes de entrar en abiertas y no cambia
        /** {@link System#nanoTime()} al empezar el trozo que se está escribiendo; 0 si no escribe. */
        volatile long escribiendoDesde;

        Conexion(Socket socket) {
            this.socket = socket;
        }
    }

    public ServidorCamara(UltimoFrame ultimo) {
        this(ultimo, ESPERA_INSTANTANEA_MS, PLAZO_CABECERA_MS, PLAZO_ESCRITURA_MS);
    }

    /** Con plazos propios, en milisegundos (las pruebas los acortan). */
    public ServidorCamara(UltimoFrame ultimo, int esperaInstantaneaMs, int plazoCabeceraMs, int plazoEscrituraMs) {
        if (esperaInstantaneaMs < 0 || plazoCabeceraMs <= 0 || plazoEscrituraMs <= 0) {
            throw new IllegalArgumentException("plazos inválidos");
        }
        this.ultimo = Objects.requireNonNull(ultimo, "ultimo");
        this.esperaInstantaneaMs = esperaInstantaneaMs;
        this.plazoCabeceraMs = plazoCabeceraMs;
        this.plazoEscrituraNs = plazoEscrituraMs * 1_000_000L;
        this.revisionNs = Math.max(50, Math.min(1000, plazoEscrituraMs / 2)) * 1_000_000L;
    }

    /**
     * Escucha en {@code 0.0.0.0:puerto} (0: cualquiera libre, para las pruebas) y arranca el hilo que acepta.
     *
     * @throws IOException si no se pudo abrir el puerto (p. ej. ocupado)
     * @throws IllegalStateException si ya se inició o se cerró
     */
    public void iniciar(int puerto) throws IOException {
        if (cerrado || escucha != null) throw new IllegalStateException(cerrado ? "servidor cerrado" : "ya escucha");
        ServerSocket ss = new ServerSocket();
        try {
            // Para volver a abrir el puerto en seguida tras cerrar (conexiones en TIME_WAIT). En Windows
            // SO_REUSEADDR deja que otro proceso use el mismo puerto, así que no se pide (como camara-web-cpp).
            if (!System.getProperty("os.name", "").startsWith("Windows")) ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[4]), puerto), MAX_CLIENTES);
            ss.setSoTimeout((int) (revisionNs / 1_000_000));
        } catch (IOException e) {
            cerrarCallado(ss);
            throw new IOException("no se pudo escuchar en 0.0.0.0:" + puerto + " (¿puerto ocupado?): " + e.getMessage(),
                    e);
        }
        synchronized (abiertas) {
            if (cerrado || escucha != null) {
                cerrarCallado(ss);
                throw new IllegalStateException(cerrado ? "servidor cerrado" : "ya escucha");
            }
            escucha = ss;
        }
        Thread t = new Thread(() -> aceptar(ss), "camara-http");
        t.setDaemon(true);
        t.start();
    }

    /** Puerto en que escucha, o -1 si no escucha. */
    public int puerto() {
        ServerSocket ss = escucha;
        return ss != null && !ss.isClosed() ? ss.getLocalPort() : -1;
    }

    /** Conexiones abiertas ahora (también las que aún envían su pedido). */
    public int clientes() {
        synchronized (abiertas) {
            return abiertas.size();
        }
    }

    public boolean escuchando() {
        ServerSocket ss = escucha;
        return !cerrado && ss != null && !ss.isClosed();
    }

    /** Idempotente; no lanza. */
    @Override
    public void close() {
        ServerSocket ss;
        List<Conexion> copia;
        synchronized (abiertas) {
            if (cerrado) return;
            cerrado = true;
            ss = escucha;
            copia = new ArrayList<>(abiertas);
        }
        if (ss != null) cerrarCallado(ss);
        for (Conexion c : copia) {
            cerrarCallado(c.socket);
            c.hilo.interrupt();
        }
    }

    // ---- hilo camara-http

    private void aceptar(ServerSocket ss) {
        long ultimaRevision = System.nanoTime();
        while (true) {
            Socket s = null;
            try {
                s = ss.accept();
            } catch (SocketTimeoutException e) {
                // nadie llegó: se revisan las escrituras
            } catch (IOException e) {
                if (ss.isClosed()) return;
                try {
                    Thread.sleep(50); // p. ej. sin descriptores libres: se reintenta
                } catch (InterruptedException i) {
                    return;
                }
            }
            if (s != null) admitir(s);
            long ahora = System.nanoTime();
            if (ahora - ultimaRevision >= revisionNs) {
                ultimaRevision = ahora;
                cortarEscriturasAtascadas(ahora);
            }
        }
    }

    private void admitir(Socket s) {
        Conexion c = new Conexion(s);
        boolean admitida;
        synchronized (abiertas) {
            if (cerrado) {
                cerrarCallado(s);
                return;
            }
            admitida = abiertas.size() < MAX_CLIENTES;
            if (admitida) {
                c.hilo = new Thread(() -> atender(c), "camara-cliente-" + (++hilosCreados));
                c.hilo.setDaemon(true);
                abiertas.add(c);
            }
        }
        if (admitida) {
            c.hilo.start();
        } else {
            rechazar(s);
        }
    }

    /** 503 a una conexión que sobra. La respuesta es corta y cabe en el búfer del socket: no bloquea. */
    private static void rechazar(Socket s) {
        try {
            OutputStream out = s.getOutputStream();
            out.write(respuestaSimple("503 Service Unavailable", "demasiados clientes\n"));
            out.flush();
            terminar(s);
        } catch (IOException e) {
            // el cliente ya se fue
        } finally {
            cerrarCallado(s);
        }
    }

    private void cortarEscriturasAtascadas(long ahora) {
        List<Conexion> copia;
        synchronized (abiertas) {
            copia = new ArrayList<>(abiertas);
        }
        for (Conexion c : copia) {
            long desde = c.escribiendoDesde;
            if (desde != 0 && ahora - desde > plazoEscrituraNs) cerrarCallado(c.socket); // su hilo sale con error
        }
    }

    // ---- hilos camara-cliente-N

    private void atender(Conexion c) {
        Socket s = c.socket;
        try {
            s.setTcpNoDelay(true);
            InputStream in = s.getInputStream();
            String cabecera = leerCabecera(s, in);
            if (cabecera == null) return; // muy larga, cortada o fuera de plazo: se cierra sin responder
            String[] pedido = lineaPedido(cabecera);
            if (pedido == null) {
                escribir(c, respuestaSimple("400 Bad Request", "pedido inválido\n"));
            } else if (!pedido[0].equals("GET")) {
                escribir(c, respuestaSimple("405 Method Not Allowed", "solo GET\n"));
            } else if (pedido[1].equals("/video")) {
                video(c, in);
                return;
            } else if (pedido[1].equals("/shot.jpg")) {
                instantanea(c);
            } else if (pedido[1].equals("/")) {
                escribir(c, respuestaSimple("200 OK", "camara-celular: " + ultimo.estado() + "\nframes: "
                        + ultimo.numero() + "\nclientes: " + clientes() + "\nrutas: /video (MJPEG), /shot.jpg\n"));
            } else {
                escribir(c, respuestaSimple("404 Not Found", "rutas: /video, /shot.jpg\n"));
            }
            terminar(s);
        } catch (IOException e) {
            // el cliente cortó, venció un plazo o se cerró el servidor
        } catch (InterruptedException e) {
            // close()
        } finally {
            synchronized (abiertas) {
                abiertas.remove(c);
            }
            cerrarCallado(s);
        }
    }

    /**
     * Lee hasta la línea vacía que termina la cabecera, con plazo total {@code plazoCabeceraMs}. {@code null} si el
     * cliente cierra antes o la cabecera pasa de {@link #MAX_CABECERA} bytes; lanza si vence el plazo.
     */
    private String leerCabecera(Socket s, InputStream in) throws IOException {
        long fin = System.nanoTime() + plazoCabeceraMs * 1_000_000L;
        byte[] b = new byte[MAX_CABECERA];
        int n = 0;
        while (true) {
            long restaMs = (fin - System.nanoTime()) / 1_000_000;
            if (restaMs <= 0) throw new SocketTimeoutException("cabecera fuera de plazo");
            s.setSoTimeout((int) restaMs);
            int k = in.read(b, n, b.length - n);
            if (k < 0) return null;
            int desde = Math.max(0, n - 3);
            n += k;
            for (int i = desde; i < n; i++) {
                if (b[i] != '\n') continue;
                boolean vacia = (i >= 1 && b[i - 1] == '\n') || (i >= 3 && b[i - 1] == '\r' && b[i - 2] == '\n'
                        && b[i - 3] == '\r');
                if (vacia) return new String(b, 0, i + 1, StandardCharsets.ISO_8859_1);
            }
            if (n == b.length) return null;
        }
    }

    /**
     * Método y ruta (sin la consulta) de la primera línea del pedido, o {@code null} si no es
     * {@code MÉTODO /ruta HTTP/x}. Las mismas reglas que {@code lineaPedido} de {@code camara-web-cpp}.
     */
    static String[] lineaPedido(String cabecera) {
        int fin = primerDe(cabecera, "\r\n");
        String linea = fin < 0 ? cabecera : cabecera.substring(0, fin);
        int a = linea.indexOf(' ');
        if (a <= 0) return null;
        int b = linea.indexOf(' ', a + 1);
        if (b < 0 || b == a + 1) return null;
        if (!linea.startsWith("HTTP/", b + 1)) return null;
        String ruta = linea.substring(a + 1, b);
        int q = primerDe(ruta, "?#");
        if (q >= 0) ruta = ruta.substring(0, q);
        if (ruta.isEmpty() || ruta.charAt(0) != '/') return null;
        return new String[] {linea.substring(0, a), ruta};
    }

    private static int primerDe(String s, String caracteres) {
        for (int i = 0; i < s.length(); i++) {
            if (caracteres.indexOf(s.charAt(i)) >= 0) return i;
        }
        return -1;
    }

    private void instantanea(Conexion c) throws IOException, InterruptedException {
        UltimoFrame.Frame f = ultimo.esperarDespuesDe(0, esperaInstantaneaMs);
        if (f == null) {
            escribir(c, respuestaSimple("503 Service Unavailable", "sin frames: " + ultimo.estado() + "\n"));
            return;
        }
        escribir(c, ascii("HTTP/1.0 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.jpeg.length
                + "\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n"));
        escribir(c, f.jpeg);
    }

    /** Hasta que el cliente se vaya, falle una escritura o se cierre el servidor. */
    private void video(Conexion c, InputStream in) throws IOException, InterruptedException {
        escribir(c, ascii("HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame"
                + "\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n"));
        long visto = 0;
        while (!cerrado) {
            UltimoFrame.Frame f = ultimo.esperarDespuesDe(visto, ESPERA_VIDEO_MS);
            if (f == null) {
                if (clienteSeFue(c.socket, in)) return;
                continue; // sin frames nuevos: se sigue esperando sin enviar nada
            }
            visto = f.numero;
            escribir(c, ascii("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.jpeg.length
                    + "\r\n\r\n"));
            escribir(c, f.jpeg);
            escribir(c, CRLF);
        }
    }

    /**
     * Sin frames nuevos, la conexión solo se libera al fallar una escritura; para que un cliente que cerró no ocupe
     * su lugar mientras la cámara está detenida, se mira si llegó su fin de flujo.
     */
    private static boolean clienteSeFue(Socket s, InputStream in) {
        try {
            s.setSoTimeout(1);
            return in.read() < 0; // un byte de más del cliente se descarta
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /** Escribe en trozos y marca cuándo empezó cada uno, para el plazo de escritura. */
    private static void escribir(Conexion c, byte[] b) throws IOException {
        OutputStream out = c.socket.getOutputStream();
        try {
            for (int i = 0; i < b.length; i += TROZO) {
                long t = System.nanoTime();
                c.escribiendoDesde = t == 0 ? 1 : t;
                out.write(b, i, Math.min(TROZO, b.length - i));
            }
        } finally {
            c.escribiendoDesde = 0;
        }
    }

    /**
     * Fin ordenado de una respuesta: FIN tras los datos y se descarta lo que el cliente envió de más, porque cerrar
     * con datos sin leer manda RST y el cliente podría perder la respuesta.
     */
    private static void terminar(Socket s) throws IOException {
        s.shutdownOutput();
        InputStream in = s.getInputStream();
        for (int n; (n = in.available()) > 0;) {
            if (in.skip(n) <= 0) break;
        }
    }

    private static byte[] respuestaSimple(String estado, String cuerpo) {
        byte[] c = cuerpo.getBytes(StandardCharsets.UTF_8);
        byte[] cab = ascii("HTTP/1.0 " + estado + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                + c.length + "\r\nConnection: close\r\n\r\n");
        byte[] r = new byte[cab.length + c.length];
        System.arraycopy(cab, 0, r, 0, cab.length);
        System.arraycopy(c, 0, r, cab.length, c.length);
        return r;
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static void cerrarCallado(Closeable c) {
        try {
            c.close();
        } catch (IOException e) {
            // cerrar es de mejor esfuerzo
        }
    }

    // ---- direcciones

    /**
     * Direcciones IPv4 de este equipo con las que otros de la red local pueden alcanzarlo, para mostrar la URL de la
     * cámara: interfaces activas, sin loopback, sin direcciones de enlace local ({@code 169.254.*}) y sin las de
     * {@link #INTERFACES_DESCARTADAS}. Las de interfaces {@code wlan*} van primero. Vacía si no hay.
     */
    public static List<String> direccionesLocales() {
        Set<String> wlan = new LinkedHashSet<>();
        Set<String> otras = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return new ArrayList<>();
            for (NetworkInterface ni : Collections.list(interfaces)) {
                String nombre = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.ROOT);
                if (!ni.isUp() || ni.isLoopback() || descartada(nombre)) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isAnyLocalAddress()
                            || a.isLinkLocalAddress()) {
                        continue;
                    }
                    (nombre.startsWith("wlan") ? wlan : otras).add(a.getHostAddress());
                }
            }
        } catch (SocketException | RuntimeException e) {
            // La lista solo sirve para mostrar la URL; algunos Android fallan al enumerar las interfaces.
        }
        List<String> r = new ArrayList<>(wlan);
        for (String d : otras) {
            if (!r.contains(d)) r.add(d);
        }
        return r;
    }

    private static boolean descartada(String nombre) {
        for (String p : INTERFACES_DESCARTADAS) {
            if (nombre.startsWith(p)) return true;
        }
        return false;
    }

    /**
     * URLs de la cámara para dar de alta en MainServer ({@code CAMERA_ADD}): {@code http://<ip>:<puerto><ruta>} por
     * cada dirección de {@link #direccionesLocales()}, o con 127.0.0.1 si no hay ninguna. {@code ruta} es
     * {@code /video} o {@code /shot.jpg}.
     */
    public static List<String> urls(int puerto, String ruta) {
        return urls(direccionesLocales(), puerto, ruta);
    }

    /** Lo mismo con las direcciones dadas. */
    public static List<String> urls(List<String> direcciones, int puerto, String ruta) {
        List<String> hosts = direcciones.isEmpty() ? Collections.singletonList("127.0.0.1") : direcciones;
        List<String> r = new ArrayList<>(hosts.size());
        for (String h : hosts) r.add("http://" + h + ":" + puerto + ruta);
        return r;
    }
}
