package mainserver.pasarela;

import mainserver.camaras.UrlCamara;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Video en vivo de las cámaras del catálogo para el navegador (arquitectura.md §1: los clientes solo hablan con
 * MainServer, nunca con las cámaras):
 * <ul>
 *   <li>{@code GET /api/camara/<id>}: 200 {@code multipart/x-mixed-replace; boundary=frame}, una parte por frame
 *       (como {@code camara-web-cpp}), a lo más {@code web.video.fps} por segundo por espectador; el lento recibe
 *       siempre el más reciente. 404 si el id no está en el catálogo tras refrescarlo; 503 {@code sin señal: <motivo>}
 *       sin frame en {@code sinSenalMs}; 503 {@code demasiados espectadores} sobre {@code web.video.maxEspectadores}
 *       por cámara. Si la cámara calla más de {@code silencioMs} con el espectador conectado, la respuesta se cierra.</li>
 *   <li>{@code GET /api/camara/<id>/foto}: 200 {@code image/jpeg} con el frame más reciente; 503 y 404 igual.</li>
 * </ul>
 * Otro método: 405. Una sola conexión por cámara ({@link LectorVideo}) reparte los frames a todos (fan-out). La URL
 * sale solo del catálogo replicado ({@link CatalogoCamaras}); si una cámara cambia de URL o sale del catálogo, su
 * lectura se cierra.
 *
 * <p><b>Hilos</b> (todos daemon):
 * <ul>
 *   <li>cada respuesta corre en el hilo {@code http-<puerto>} de su conexión, que ya crea la pasarela;</li>
 *   <li>{@code pasarela-video-<cámara>-<n>}: un lector por cámara con espectadores ({@link LectorVideo}); se crea con
 *       el primero y se detiene {@code graciaMs} después de que se va el último;</li>
 *   <li>{@code pasarela-video-vigilante}: corta las escrituras que no avanzan en {@code escrituraMs} (cliente que no
 *       lee: {@code setSoTimeout} no cubre escrituras), detiene los lectores sin espectadores y reconecta los que no
 *       avanzan (D-26);</li>
 *   <li>{@code pasarela-video-catalogo}: mientras haya lectores, refresca el catálogo cada {@code catalogoMs} y cierra
 *       los lectores cuya cámara cambió de URL o desapareció ({@code CAMERA_REMOVE}).</li>
 * </ul>
 *
 * <p><b>Candados:</b> el monitor de {@code candado} protege {@code lectores}, los contadores de cada lector y el paso
 * a {@code cerrado}; nunca se hace E/S con él tomado. {@code salidas} es un conjunto concurrente; cada
 * {@link Salida} publica en un campo {@code volatile} desde cuándo escribe. Los frames tienen su propio candado
 * ({@link FrameReciente}) y el catálogo el suyo ({@link CatalogoCamaras}); ninguno se toma dentro de otro.
 */
final class VideoCamaras implements AutoCloseable {
    static final String PREFIJO = "/api/camara/";
    private static final int TROZO = 16 * 1024;
    private static final byte[] CABECERA_VIDEO = ("HTTP/1.1 200 OK\r\n"
            + "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n"
            + "Cache-Control: no-cache, no-store\r\n"
            + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);

    /**
     * Plazos del video, en milisegundos (las pruebas los acortan).
     *
     * @param sinSenalMs    sin frame al conectarse durante este plazo: 503 sin señal
     * @param silencioMs    la cámara calla este plazo con el espectador conectado: se cierra la respuesta
     * @param graciaMs      el lector sigue este plazo después de irse el último espectador
     * @param catalogoMs    edad máxima del catálogo en caché; cada cuánto se revisa con lectores activos
     * @param refrescoMinMs un id desconocido vuelve a pedir el catálogo solo si tiene al menos esta edad
     * @param escrituraMs   una escritura al navegador que no avanza en este plazo cierra la conexión
     * @param conexionMs    plazo para conectar con la cámara
     * @param lecturaMs     plazo de cada lectura del socket de la cámara
     * @param esperaMinMs   primera espera antes de reconectar; se duplica en cada fallo
     * @param esperaMaxMs   tope de la espera creciente
     * @param atascoMs      un lector sin avanzar este plazo se reconecta (D-26 caso 2)
     * @param maxBytesFrame tamaño máximo de un JPEG
     */
    record Plazos(int sinSenalMs, int silencioMs, int graciaMs, int catalogoMs, int refrescoMinMs, int escrituraMs,
                  int conexionMs, int lecturaMs, int esperaMinMs, int esperaMaxMs, int atascoMs, int maxBytesFrame) {
        Plazos {
            if (sinSenalMs < 1 || silencioMs < 1 || graciaMs < 1 || catalogoMs < 1 || refrescoMinMs < 0
                    || escrituraMs < 1 || conexionMs < 1 || lecturaMs < 1 || esperaMinMs < 1 || esperaMaxMs < esperaMinMs
                    || maxBytesFrame < 1024) {
                throw new IllegalArgumentException("plazos de video inválidos");
            }
            if (atascoMs <= (long) conexionMs + lecturaMs + 1000 || atascoMs <= esperaMaxMs + 1000) {
                throw new IllegalArgumentException("atascoMs debe superar conexión + lectura + 1 s y la espera máxima + 1 s");
            }
        }

        static Plazos porOmision() {
            return new Plazos(5000, 5000, 10_000, 5000, 1000, 5000, 3000, 5000, 500, 5000, 20_000, 8 * 1024 * 1024);
        }
    }

    /** Una respuesta de video o foto abierta: para el plazo de escritura y para cerrarla al detener la pasarela. */
    private static final class Salida {
        final Socket socket;
        final OutputStream out;
        /** {@link System#nanoTime()} al empezar el trozo en curso; 0 si no escribe. */
        volatile long escribiendoDesde;

        Salida(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }
    }

    private final CatalogoCamaras catalogo;
    private final FuenteCatalogo fuente;
    private final Plazos p;
    private final int fps;
    private final int maxEspectadores;
    private final long periodoNs;

    private final Object candado = new Object();
    private final Map<Integer, LectorVideo> lectores = new HashMap<>();
    private final Set<Salida> salidas = ConcurrentHashMap.newKeySet();
    private int generacion;
    private volatile boolean cerrado;
    private Thread vigilante;
    private Thread revisorCatalogo;

    VideoCamaras(FuenteCatalogo fuente, Plazos p, int fps, int maxEspectadores) {
        if (fps < 1 || maxEspectadores < 1) throw new IllegalArgumentException("fps y maxEspectadores deben ser positivos");
        this.fuente = fuente;
        this.p = p;
        this.fps = fps;
        this.maxEspectadores = maxEspectadores;
        this.periodoNs = 1_000_000_000L / fps;
        this.catalogo = new CatalogoCamaras(fuente, p.catalogoMs(), p.refrescoMinMs());
    }

    /** Arranca el vigilante y el revisor del catálogo. */
    void iniciar() {
        synchronized (candado) {
            if (cerrado || vigilante != null) return;
            vigilante = new Thread(this::vigilar, "pasarela-video-vigilante");
            vigilante.setDaemon(true);
            revisorCatalogo = new Thread(this::revisarCatalogo, "pasarela-video-catalogo");
            revisorCatalogo.setDaemon(true);
            vigilante.start();
            revisorCatalogo.start();
        }
    }

    /** Cierra lectores y respuestas abiertas e interrumpe los hilos propios; no espera a que terminen. */
    @Override
    public void close() {
        List<LectorVideo> todos;
        Thread v, r;
        synchronized (candado) {
            if (cerrado) return;
            cerrado = true;
            todos = new ArrayList<>(lectores.values());
            lectores.clear();
            v = vigilante;
            r = revisorCatalogo;
        }
        if (v != null) v.interrupt();
        if (r != null) r.interrupt();
        if (fuente instanceof AutoCloseable ac) {
            try {
                ac.close();
            } catch (Exception ignorada) {
                // de mejor esfuerzo
            }
        }
        for (LectorVideo l : todos) l.cerrar("pasarela detenida");
        for (Salida s : salidas) cerrarCallado(s.socket);
    }

    // ---------------------------------------------------------------- rutas

    /** {@code /api/camara/<id>} y {@code /api/camara/<id>/foto}. Los errores van como {@link HttpError}. */
    void atender(Peticion req, Socket s, OutputStream out) throws IOException, HttpError {
        String resto = req.ruta.substring(PREFIJO.length());
        boolean foto = resto.endsWith("/foto");
        if (foto) resto = resto.substring(0, resto.length() - "/foto".length());
        int id = idCamara(resto);
        if (id < 0) throw new HttpError(404, "no encontrado");
        if (!req.metodo.equals("GET")) throw new HttpError(405, "método no permitido");
        String url = urlDe(id);
        UrlCamara dir;
        try {
            dir = UrlCamara.interpretar(url);
        } catch (IllegalArgumentException e) {
            throw new HttpError(503, "sin señal: URL de la cámara inválida en el catálogo");
        }
        LectorVideo l = reservar(id, url, dir, !foto);
        Salida sal = new Salida(s, out);
        salidas.add(sal);
        try {
            if (cerrado) return;
            if (foto) foto(l, sal);
            else video(l, sal);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            salidas.remove(sal);
            liberar(l, !foto);
        }
    }

    /** Número de cámara en decimal (0 a 65535), o -1 si no lo es. */
    static int idCamara(String s) {
        if (s.isEmpty() || s.length() > 5) return -1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') return -1;
        }
        int v = Integer.parseInt(s);
        return v <= 0xFFFF ? v : -1;
    }

    private String urlDe(int id) throws HttpError {
        try {
            String url = catalogo.camaras(false).get(id);
            if (url == null) url = catalogo.camaras(true).get(id); // id desconocido: se refresca una vez
            if (url == null) throw new HttpError(404, "cámara desconocida");
            return url;
        } catch (IOException e) {
            throw new HttpError(503, "sin catálogo: " + e.getMessage());
        }
    }

    private LectorVideo reservar(int id, String url, UrlCamara dir, boolean espectador) throws HttpError {
        LectorVideo viejo = null;
        LectorVideo l;
        try {
            synchronized (candado) {
                if (cerrado) throw new HttpError(503, "pasarela detenida");
                l = lectores.get(id);
                if (l != null && !l.url.equals(url)) { // el catálogo cambió la URL
                    lectores.remove(id);
                    viejo = l;
                    l = null;
                }
                if (l != null && espectador && l.espectadores >= maxEspectadores) {
                    throw new HttpError(503, "demasiados espectadores");
                }
                if (l == null) {
                    l = new LectorVideo(id, url, dir, p, fps, ++generacion);
                    lectores.put(id, l);
                    l.iniciar();
                }
                if (espectador) l.espectadores++;
                else l.fotos++;
            }
        } finally {
            if (viejo != null) viejo.cerrar("la cámara cambió de URL");
        }
        return l;
    }

    private void liberar(LectorVideo l, boolean espectador) {
        synchronized (candado) {
            if (espectador) l.espectadores--;
            else l.fotos--;
            if (l.espectadores + l.fotos == 0) l.soloDesdeNs = System.nanoTime();
        }
    }

    /** Primer frame: el más reciente si llegó hace menos de {@code sinSenalMs}; si no, se espera uno nuevo. */
    private FrameReciente.Frame primero(LectorVideo l) throws InterruptedException, HttpError {
        long ahora = System.nanoTime();
        long plazo = FrameReciente.ms(p.sinSenalMs());
        FrameReciente.Frame f = l.frames.esperar(0, ahora - plazo, ahora, ahora + plazo);
        if (f == null) throw new HttpError(503, "sin señal: " + l.frames.motivo());
        return f;
    }

    private void video(LectorVideo l, Salida sal) throws IOException, InterruptedException, HttpError {
        FrameReciente.Frame f = primero(l);
        escribir(sal, CABECERA_VIDEO);
        long silencio = FrameReciente.ms(p.silencioMs());
        while (!cerrado) {
            long inicio = System.nanoTime();
            escribir(sal, f.parte());
            // Siguiente: el más reciente, no antes de un período (fps) y mientras la cámara no calle más del plazo.
            f = l.frames.esperar(f.numero, f.llegadaNs, inicio + periodoNs, f.llegadaNs + silencio);
            if (f == null) return; // la cámara calló, cambió o se cerró: el cliente reintenta
        }
    }

    private void foto(LectorVideo l, Salida sal) throws IOException, InterruptedException, HttpError {
        FrameReciente.Frame f = primero(l);
        escribir(sal, ("HTTP/1.1 200 OK\r\nContent-Length: " + f.jpeg.length
                + "\r\nContent-Type: image/jpeg\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        escribir(sal, f.jpeg);
    }

    /** Escribe en trozos y marca cuándo empieza cada uno, para el plazo de escritura del vigilante. */
    private static void escribir(Salida sal, byte[] b) throws IOException {
        try {
            for (int i = 0; i < b.length; i += TROZO) {
                long t = System.nanoTime();
                sal.escribiendoDesde = t == 0 ? 1 : t;
                sal.out.write(b, i, Math.min(TROZO, b.length - i));
            }
            sal.out.flush();
        } finally {
            sal.escribiendoDesde = 0;
        }
    }

    // ---------------------------------------------------------------- hilos propios

    private void vigilar() {
        long tick = Math.max(10, Math.min(1000, Math.min(p.escrituraMs(), p.graciaMs()) / 2));
        long escrituraNs = FrameReciente.ms(p.escrituraMs());
        long graciaNs = FrameReciente.ms(p.graciaMs());
        long atascoNs = FrameReciente.ms(p.atascoMs());
        while (!cerrado) {
            try {
                Thread.sleep(tick);
            } catch (InterruptedException e) {
                return;
            }
            long ahora = System.nanoTime();
            for (Salida s : salidas) {
                long desde = s.escribiendoDesde;
                if (desde != 0 && ahora - desde > escrituraNs) cerrarCallado(s.socket); // su hilo sale con error
            }
            List<LectorVideo> parar = new ArrayList<>();
            List<LectorVideo> activos;
            synchronized (candado) {
                lectores.values().removeIf(l -> {
                    boolean solo = l.espectadores + l.fotos == 0 && ahora - l.soloDesdeNs >= graciaNs;
                    if (solo) parar.add(l);
                    return solo;
                });
                activos = new ArrayList<>(lectores.values());
            }
            for (LectorVideo l : parar) l.cerrar("sin espectadores");
            for (LectorVideo l : activos) {
                if (l.atascado(ahora, atascoNs)) l.reiniciarConexion();
            }
        }
    }

    private void revisarCatalogo() {
        while (!cerrado) {
            try {
                Thread.sleep(p.catalogoMs());
            } catch (InterruptedException e) {
                return;
            }
            boolean hay;
            synchronized (candado) {
                hay = !lectores.isEmpty();
            }
            if (!hay) continue;
            Map<Integer, String> m;
            try {
                m = catalogo.camaras(false);
            } catch (IOException e) {
                continue; // sin catálogo: se conservan las lecturas
            }
            List<LectorVideo> cerrar = new ArrayList<>();
            List<String> motivos = new ArrayList<>();
            synchronized (candado) {
                lectores.values().removeIf(l -> {
                    String u = m.get(l.camara);
                    if (u != null && u.equals(l.url)) return false;
                    cerrar.add(l);
                    motivos.add(u == null ? "la cámara salió del catálogo" : "la cámara cambió de URL");
                    return true;
                });
            }
            for (int i = 0; i < cerrar.size(); i++) cerrar.get(i).cerrar(motivos.get(i));
        }
    }

    private static void cerrarCallado(Socket s) {
        try {
            s.close();
        } catch (IOException ignorada) {
            // ya cerrado
        }
    }
}
