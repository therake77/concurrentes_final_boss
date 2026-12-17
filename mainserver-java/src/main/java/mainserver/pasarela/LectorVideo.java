package mainserver.pasarela;

import mainserver.camaras.LectorMjpeg;
import mainserver.camaras.UrlCamara;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;

/**
 * Lectura de una cámara para la pasarela: <b>una sola conexión</b> a la cámara, cuyos frames reparten
 * {@link VideoCamaras} entre todos los espectadores (fan-out). Usa {@link LectorMjpeg}: MJPEG continuo o, si la
 * cámara responde {@code image/jpeg}, una instantánea que se vuelve a pedir a {@code web.video.fps} (D-28).
 * Plazos de conexión y de lectura en el socket; si la cámara corta o calla, reconecta con espera creciente (D-26).
 *
 * <p><b>Hilo:</b> {@code pasarela-video-<cámara>-<n>} (daemon), uno por lectura; termina con {@link #cerrar}.
 * <b>Candados:</b> los frames van en {@link FrameReciente} (su propio candado). Los contadores {@code espectadores},
 * {@code fotos} y {@code soloDesdeNs} los protege el candado de {@link VideoCamaras}. {@code cerrado},
 * {@code actual} y {@code latidoNs} son {@code volatile}: los lee el vigilante y {@link #cerrar} desde otros hilos.
 */
final class LectorVideo {
    final int camara;
    final String url;
    final FrameReciente frames = new FrameReciente();

    // Protegidos por el candado de VideoCamaras.
    int espectadores;
    int fotos;
    long soloDesdeNs = System.nanoTime();

    private final UrlCamara direccion;
    private final VideoCamaras.Plazos p;
    private final long periodoNs;
    private final Thread hilo;
    private volatile boolean cerrado;
    private volatile LectorMjpeg actual;
    private volatile long latidoNs = System.nanoTime();

    LectorVideo(int camara, String url, UrlCamara direccion, VideoCamaras.Plazos p, int fps, int generacion) {
        this.camara = camara;
        this.url = url;
        this.direccion = direccion;
        this.p = p;
        this.periodoNs = 1_000_000_000L / fps;
        this.hilo = new Thread(this::correr, "pasarela-video-" + camara + "-" + generacion);
        this.hilo.setDaemon(true);
    }

    void iniciar() {
        hilo.start();
    }

    /** Detiene la lectura y despierta a los espectadores (sus respuestas terminan). Idempotente; no espera. */
    void cerrar(String motivo) {
        cerrado = true;
        frames.cerrar(motivo);
        LectorMjpeg a = actual;
        if (a != null) a.close();
        hilo.interrupt();
    }

    /** true si el hilo lleva más de {@code atascoNs} sin avanzar (D-26 caso 2). */
    boolean atascado(long ahoraNs, long atascoNs) {
        return !cerrado && ahoraNs - latidoNs > atascoNs;
    }

    /** Cierra la conexión en curso: el hilo recibe una excepción y reconecta. */
    void reiniciarConexion() {
        latidoNs = System.nanoTime();
        frames.motivo("la cámara no avanzaba; se reconecta");
        LectorMjpeg a = actual;
        if (a != null) a.close();
    }

    private void correr() {
        long espera = p.esperaMinMs();
        long proximo = System.nanoTime();
        try {
            while (!cerrado) {
                latidoNs = System.nanoTime();
                long dormirNs = 0;
                LectorMjpeg l = new LectorMjpeg(direccion, p.conexionMs(), p.lecturaMs(), p.maxBytesFrame());
                actual = l;
                try {
                    if (cerrado) return;
                    l.conectar();
                    latidoNs = System.nanoTime();
                    frames.motivo("la cámara no envía frames");
                    if (l.esInstantanea()) {
                        frames.publicar(l.siguienteJpeg());
                        espera = p.esperaMinMs();
                        long n = System.nanoTime();
                        proximo = (n - proximo > periodoNs) ? n + periodoNs : proximo + periodoNs;
                        dormirNs = proximo - System.nanoTime();
                    } else {
                        while (!cerrado) {
                            byte[] jpeg = l.siguienteJpeg();
                            latidoNs = System.nanoTime();
                            frames.publicar(jpeg);
                            espera = p.esperaMinMs();
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    if (cerrado) return;
                    frames.motivo(describir(e));
                    latidoNs = System.nanoTime();
                    Thread.sleep(espera);
                    espera = Math.min(espera * 2, p.esperaMaxMs());
                } finally {
                    l.close();
                    actual = null;
                }
                if (dormirNs > 0) Thread.sleep(dormirNs / 1_000_000L, (int) (dormirNs % 1_000_000L));
            }
        } catch (InterruptedException e) {
            // cerrar()
        } finally {
            frames.cerrar(cerrado ? "lectura cerrada" : "lectura terminada");
        }
    }

    private static String describir(Exception e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (e instanceof ConnectException) return "no se pudo conectar con la cámara (" + m + ")";
        if (e instanceof SocketTimeoutException) return "la cámara no respondió a tiempo";
        if (e instanceof EOFException) return "la cámara cerró la conexión";
        return m;
    }
}
