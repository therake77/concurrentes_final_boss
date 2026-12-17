package mainserver.pasarela;

import mainserver.config.ClusterConfig;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pasarela web (docs/pasarela-web.md): sirve la aplicación web y hace de túnel de tramas entre el navegador (SSE
 * de bajada, POST de subida) y los puertos de clientes y archivos de los nodos. HTTP/1.1 escrito a mano sobre
 * {@link ServerSocket}, un hilo por conexión, una petición por conexión.
 *
 * <p>Además sirve el video en vivo de las cámaras del catálogo ({@code GET /api/camara/<id>} y
 * {@code GET /api/camara/<id>/foto}, ver {@link VideoCamaras}): una sola conexión por cámara repartida a todos los
 * navegadores. Claves opcionales {@code web.video.fps} (5) y {@code web.video.maxEspectadores} (16, por cámara).
 *
 * <p><b>Hilos:</b> {@code pasarela-aceptar}, {@code http-<puerto>} por conexión, {@code pasarela-reloj} (plazos de
 * escritura de los túneles), los de cada {@link Tunel} y los de {@link VideoCamaras}.
 */
public final class Pasarela implements AutoCloseable {
    private static final int PLAZO_LECTURA_MS = 30_000;
    private static final long DRENAJE_MAX = 4L << 20;
    private static final int DRENAJE_PLAZO_MS = 2_000;

    private final ClusterConfig config;
    private final Path raiz;
    private final ServerSocket servidor;
    private final int heartbeatMs;
    private final int maxBody;
    private final int maxTuneles;
    private final VideoCamaras video;
    private final ConcurrentHashMap<String, Tunel> tuneles = new ConcurrentHashMap<>();
    private final AtomicInteger abiertos = new AtomicInteger();
    private final SecureRandom azar = new SecureRandom();
    private final ScheduledThreadPoolExecutor reloj = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "pasarela-reloj");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean parada;

    /** Enlaza el puerto (0 = uno libre) pero no acepta conexiones hasta {@link #iniciar()}. */
    public Pasarela(ClusterConfig config, int puerto, Path carpetaEstatica, String bind) throws IOException {
        this(config, puerto, carpetaEstatica, bind, null, null);
    }

    /**
     * Con un catálogo y plazos de video propios (las pruebas usan uno falso y plazos cortos); {@code null} toma el
     * catálogo de los nodos ({@link CatalogoNodos}) y {@link VideoCamaras.Plazos#porOmision()}.
     */
    Pasarela(ClusterConfig config, int puerto, Path carpetaEstatica, String bind, FuenteCatalogo catalogo,
             VideoCamaras.Plazos plazosVideo) throws IOException {
        this.config = config;
        this.heartbeatMs = config.getInt("web.heartbeat", 15000);
        this.maxBody = config.getInt("web.maxBody", 2097152);
        this.maxTuneles = config.getInt("web.maxTunnels", 16);
        if (heartbeatMs < 1) throw new IOException("web.heartbeat debe ser positivo");
        if (maxBody < 0) throw new IOException("web.maxBody no puede ser negativo");
        if (maxTuneles < 1) throw new IOException("web.maxTunnels debe ser positivo");
        int fps = config.getInt("web.video.fps", 5);
        int maxEspectadores = config.getInt("web.video.maxEspectadores", 16);
        if (fps < 1 || fps > 60) throw new IOException("web.video.fps debe estar entre 1 y 60");
        if (maxEspectadores < 1) throw new IOException("web.video.maxEspectadores debe ser positivo");
        this.raiz = carpetaEstatica.toAbsolutePath().normalize();
        if (!Files.isDirectory(raiz)) throw new IOException("--static no es una carpeta: " + carpetaEstatica);
        reloj.setRemoveOnCancelPolicy(true);
        this.servidor = new ServerSocket();
        servidor.setReuseAddress(true);
        servidor.bind(new InetSocketAddress(InetAddress.getByName(bind), puerto), 128);
        this.video = new VideoCamaras(catalogo != null ? catalogo : new CatalogoNodos(config),
                plazosVideo != null ? plazosVideo : VideoCamaras.Plazos.porOmision(), fps, maxEspectadores);
    }

    public int puerto() {
        return servidor.getLocalPort();
    }

    public void iniciar() {
        video.iniciar();
        Thread t = new Thread(this::aceptar, "pasarela-aceptar");
        t.setDaemon(false);
        t.start();
    }

    @Override
    public void close() {
        parada = true;
        try {
            servidor.close();
        } catch (IOException ignorada) {
            // ya cerrado
        }
        for (Tunel t : new ArrayList<>(tuneles.values())) t.cerrar(null);
        video.close();
        reloj.shutdownNow();
    }

    private void aceptar() {
        while (!parada) {
            Socket s;
            try {
                s = servidor.accept();
            } catch (IOException e) {
                if (parada) return;
                continue;
            }
            Thread t = new Thread(() -> atender(s), "http-" + s.getPort());
            t.setDaemon(true);
            t.start();
        }
    }

    void olvidar(Tunel t) {
        if (tuneles.remove(t.id, t)) abiertos.decrementAndGet();
    }

    // ---------------------------------------------------------------- una conexión HTTP

    private void atender(Socket s) {
        boolean conservar = false; // true cuando un túnel se queda con el socket (SSE)
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout(PLAZO_LECTURA_MS);
            InputStream in = new java.io.BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = s.getOutputStream();
            try {
                Peticion req = Peticion.leer(in);
                conservar = despachar(req, s, in, out);
            } catch (HttpError e) {
                responder(out, e.code, "text/plain; charset=utf-8", linea(e.getMessage()));
                drenar(s, in);
            }
            if (!conservar) {
                try {
                    s.shutdownOutput();
                } catch (IOException ignorada) {
                    // el cliente ya se fue
                }
            }
        } catch (IOException e) {
            // conexión cortada o vencida antes de tener una petición completa
        } finally {
            if (!conservar) {
                try {
                    s.close();
                } catch (IOException ignorada) {
                    // ya cerrado
                }
            }
        }
    }

    /** Descarta (sin guardar) lo que el cliente siga enviando, para que el cierre no le pise la respuesta. */
    private void drenar(Socket s, InputStream in) {
        try {
            s.shutdownOutput();
        } catch (IOException ignorada) {
            return;
        }
        long limite = System.nanoTime() + DRENAJE_PLAZO_MS * 1_000_000L;
        long total = 0;
        byte[] basura = new byte[16384];
        try {
            while (total < DRENAJE_MAX) {
                long resto = (limite - System.nanoTime()) / 1_000_000L;
                if (resto <= 0) return;
                s.setSoTimeout((int) resto);
                int n = in.read(basura);
                if (n < 0) return;
                total += n;
            }
        } catch (IOException e) {
            // plazo vencido o conexión cortada
        }
    }

    /** @return true si el socket pasó a manos de un túnel y no hay que cerrarlo */
    private boolean despachar(Peticion req, Socket s, InputStream in, OutputStream out) throws IOException, HttpError {
        String m = req.metodo;
        if (!m.equals("GET") && !m.equals("POST") && !m.equals("DELETE")) throw new HttpError(405, "método no permitido");
        String origin = req.cabecera("origin");
        if (origin != null) {
            String host = req.cabecera("host");
            if (host == null || !origin.equalsIgnoreCase("http://" + host)) throw new HttpError(403, "origen no permitido");
        }
        String ruta = req.ruta;
        if (ruta.equals("/api/config")) {
            soloMetodo(req, "GET");
            respondeConfig(out);
        } else if (ruta.equals("/api/conectar")) {
            soloMetodo(req, "GET");
            return conectar(req, s, in, out);
        } else if (ruta.startsWith("/api/tunel/")) {
            String id = ruta.substring("/api/tunel/".length());
            if (m.equals("POST")) enviar(req, id, in, out);
            else if (m.equals("DELETE")) cerrarTunel(id, out);
            else throw new HttpError(405, "método no permitido");
        } else if (ruta.startsWith(VideoCamaras.PREFIJO)) {
            video.atender(req, s, out);
        } else {
            soloMetodo(req, "GET");
            estatico(ruta, out);
        }
        return false;
    }

    private static void soloMetodo(Peticion req, String esperado) throws HttpError {
        if (!req.metodo.equals(esperado)) throw new HttpError(405, "método no permitido");
    }

    // ---------------------------------------------------------------- respuestas

    private static byte[] linea(String texto) {
        return (texto + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static String texto(int codigo) {
        switch (codigo) {
            case 200: return "OK";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 411: return "Length Required";
            case 413: return "Payload Too Large";
            case 431: return "Request Header Fields Too Large";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            case 504: return "Gateway Timeout";
            default: return "Error";
        }
    }

    private static void responder(OutputStream out, int codigo, String tipo, byte[] cuerpo) throws IOException {
        String cab = "HTTP/1.1 " + codigo + " " + texto(codigo) + "\r\n"
                + "Content-Length: " + cuerpo.length + "\r\n"
                + "Content-Type: " + tipo + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        byte[] c = cab.getBytes(StandardCharsets.ISO_8859_1);
        byte[] todo = new byte[c.length + cuerpo.length];
        System.arraycopy(c, 0, todo, 0, c.length);
        System.arraycopy(cuerpo, 0, todo, c.length, cuerpo.length);
        out.write(todo);
        out.flush();
    }

    // ---------------------------------------------------------------- rutas simples

    private void respondeConfig(OutputStream out) throws IOException {
        List<Integer> ids = new ArrayList<>();
        for (ClusterConfig.NodeAddress n : config.nodes) ids.add(n.id);
        java.util.Collections.sort(ids);
        StringBuilder sb = new StringBuilder("nodos=");
        for (int i = 0; i < ids.size(); i++) sb.append(i == 0 ? "" : ",").append(ids.get(i));
        sb.append("\nclient.connect.timeout=").append(config.connectTimeoutMs);
        sb.append("\nclient.request.timeout=").append(config.requestTimeoutMs).append('\n');
        responder(out, 200, "text/plain; charset=utf-8", sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> consulta(String q) throws HttpError {
        Map<String, String> m = new HashMap<>();
        if (q.isEmpty()) return m;
        for (String par : q.split("&", -1)) {
            if (par.isEmpty()) continue;
            int i = par.indexOf('=');
            String k = i < 0 ? par : par.substring(0, i);
            String v = i < 0 ? "" : par.substring(i + 1);
            try {
                m.putIfAbsent(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                throw new HttpError(400, "parámetro mal codificado");
            }
        }
        return m;
    }

    // ---------------------------------------------------------------- estáticos

    private static String tipoDe(String archivo) {
        int p = archivo.lastIndexOf('.');
        if (p < 0) return null;
        switch (archivo.substring(p).toLowerCase(Locale.ROOT)) {
            case ".html": return "text/html; charset=utf-8";
            case ".js": return "text/javascript; charset=utf-8";
            case ".css": return "text/css; charset=utf-8";
            case ".svg": return "image/svg+xml";
            case ".png": return "image/png";
            case ".ico": return "image/x-icon";
            default: return null;
        }
    }

    /** Decodifica %xx como UTF-8; devuelve null si el escape es inválido. */
    private static String decodificar(String ruta) {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < ruta.length(); i++) {
            char c = ruta.charAt(i);
            if (c == '%') {
                if (i + 2 >= ruta.length()) return null;
                int h = Character.digit(ruta.charAt(i + 1), 16), l = Character.digit(ruta.charAt(i + 2), 16);
                if (h < 0 || l < 0) return null;
                b.write(h * 16 + l);
                i += 2;
            } else {
                byte[] cb = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                b.write(cb, 0, cb.length);
            }
        }
        return b.toString(StandardCharsets.UTF_8);
    }

    private void estatico(String rutaCruda, OutputStream out) throws IOException, HttpError {
        String ruta = decodificar(rutaCruda);
        if (ruta == null || ruta.contains("..") || ruta.indexOf('\\') >= 0 || ruta.indexOf('\0') >= 0
                || ruta.startsWith("/api/") || rutaCruda.startsWith("/api/")) {
            throw new HttpError(404, "no encontrado");
        }
        String rel = ruta.equals("/") ? "index.html" : ruta.substring(1);
        String tipo = tipoDe(rel);
        if (tipo == null) throw new HttpError(404, "no encontrado");
        Path archivo;
        try {
            archivo = raiz.resolve(rel).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            throw new HttpError(404, "no encontrado");
        }
        if (!archivo.startsWith(raiz) || !Files.isRegularFile(archivo)) throw new HttpError(404, "no encontrado");
        byte[] datos;
        try {
            datos = Files.readAllBytes(archivo);
        } catch (IOException e) {
            throw new HttpError(404, "no encontrado");
        }
        responder(out, 200, tipo, datos);
    }

    // ---------------------------------------------------------------- túneles

    private boolean reservar() {
        while (true) {
            int a = abiertos.get();
            if (a >= maxTuneles) return false;
            if (abiertos.compareAndSet(a, a + 1)) return true;
        }
    }

    /** GET /api/conectar: abre el túnel y se queda vigilando el SSE. */
    private boolean conectar(Peticion req, Socket http, InputStream in, OutputStream out) throws IOException, HttpError {
        Map<String, String> q = consulta(req.consulta);
        String sNodo = q.get("nodo"), puerto = q.get("puerto");
        if (sNodo == null || puerto == null) throw new HttpError(400, "faltan nodo o puerto");
        int idNodo;
        try {
            idNodo = Integer.parseInt(sNodo);
        } catch (NumberFormatException e) {
            throw new HttpError(400, "nodo mal formado");
        }
        ClusterConfig.NodeAddress dir = config.node(idNodo);
        if (dir == null) throw new HttpError(400, "nodo desconocido");
        int puertoNodo;
        if (puerto.equals("clientes")) puertoNodo = dir.clientPort;
        else if (puerto.equals("archivos")) puertoNodo = dir.filesPort;
        else throw new HttpError(400, "puerto debe ser clientes o archivos");
        if (!reservar()) throw new HttpError(503, "demasiados túneles abiertos");

        Socket nodo = new Socket();
        try {
            nodo.connect(new InetSocketAddress(dir.host, puertoNodo), config.connectTimeoutMs);
            nodo.setTcpNoDelay(true);
        } catch (IOException e) {
            abiertos.decrementAndGet();
            try {
                nodo.close();
            } catch (IOException ignorada) {
                // nada que cerrar
            }
            throw new HttpError(502, "no se pudo conectar al nodo " + idNodo);
        }
        byte[] aleatorio = new byte[16];
        azar.nextBytes(aleatorio);
        String id = HexFormat.of().formatHex(aleatorio);
        Tunel t;
        try {
            t = new Tunel(this, id, nodo, http, heartbeatMs);
        } catch (IOException e) {
            abiertos.decrementAndGet();
            try {
                nodo.close();
            } catch (IOException ignorada) {
                // nada que cerrar
            }
            throw e;
        }
        tuneles.put(id, t);
        if (parada) { // cerrada mientras se abría
            t.cerrar(null);
            return true;
        }
        http.setSoTimeout(0);
        if (!t.abrirSse()) return true;
        t.iniciarLector();
        // Este hilo vigila el SSE: el navegador no envía nada más, así que fin de archivo o error es un cierre.
        byte[] basura = new byte[256];
        try {
            while (in.read(basura) >= 0) {
                // se ignora
            }
        } catch (IOException e) {
            // cerrado
        }
        t.cerrar(null);
        return true;
    }

    /** POST /api/tunel/<id>. */
    private void enviar(Peticion req, String id, InputStream in, OutputStream out) throws IOException, HttpError {
        if (req.transferEncoding || req.contentLength < 0) throw new HttpError(411, "se requiere Content-Length");
        if (req.contentLength > maxBody) throw new HttpError(413, "cuerpo mayor que web.maxBody");
        Tunel t = tuneles.get(id);
        if (t == null) throw new HttpError(404, "túnel desconocido o cerrado");
        byte[] cuerpo = in.readNBytes((int) req.contentLength);
        req.cuerpoLeido = true;
        if (cuerpo.length != req.contentLength) throw new EOFException(); // el cliente se fue a mitad
        if (!tramasCompletas(cuerpo)) throw new HttpError(400, "el cuerpo no se corta en tramas completas");
        t.escribir(cuerpo, config.requestTimeoutMs, reloj);
        responder(out, 204, "text/plain; charset=utf-8", new byte[0]);
    }

    /** El cuerpo debe cortarse exactamente en una o más tramas con largo entre 1 y 1048577. */
    static boolean tramasCompletas(byte[] b) {
        int pos = 0;
        if (b.length == 0) return false;
        while (pos < b.length) {
            if (b.length - pos < 4) return false;
            long largo = ((b[pos] & 0xFFL) << 24) | ((b[pos + 1] & 0xFFL) << 16) | ((b[pos + 2] & 0xFFL) << 8)
                    | (b[pos + 3] & 0xFFL);
            if (largo < 1 || largo > Tunel.LARGO_MAX) return false;
            if (b.length - pos < 4 + largo) return false;
            pos += (int) (4 + largo);
        }
        return true;
    }

    /** DELETE /api/tunel/<id>. */
    private void cerrarTunel(String id, OutputStream out) throws IOException, HttpError {
        Tunel t = tuneles.get(id);
        if (t == null) throw new HttpError(404, "túnel desconocido o cerrado");
        t.cerrar("cliente");
        responder(out, 204, "text/plain; charset=utf-8", new byte[0]);
    }
}
