package vigia.nucleo;

import java.util.Objects;

/**
 * Último frame JPEG capturado por la cámara del celular (D-28): lo escribe el hilo de captura y lo leen los hilos de
 * conexión de {@link ServidorCamara}. Seguro entre hilos. Solo se guarda el más reciente: quien lee tarde se salta
 * los intermedios.
 *
 * <p>Cada {@link #publicar} numera el frame (1, 2, 3…); quien ya entregó el frame {@code n} espera uno con número
 * mayor que {@code n}. {@link #limpiar} quita el frame sin tocar la numeración, para que {@code /shot.jpg} no sirva
 * una imagen vieja como si la cámara viviera (D-26: «la cámara no responde»).
 *
 * <p><b>Hilos:</b> ninguno propio. <b>Candado:</b> el monitor de {@code candado} protege el frame, el contador y el
 * estado; los que esperan un frame nuevo esperan en él y {@link #publicar} los despierta con {@code notifyAll}.
 */
public final class UltimoFrame {
    /** Un frame publicado. Inmutable mientras nadie cambie el arreglo, que no se copia. */
    public static final class Frame {
        /** Número de publicación, desde 1. */
        public final long numero;
        public final byte[] jpeg;

        public Frame(long numero, byte[] jpeg) {
            this.numero = numero;
            this.jpeg = jpeg;
        }
    }

    private final Object candado = new Object();
    private Frame frame; // null: sin frame (todavía no hay, o se limpió)
    private long numero;
    private String estado = "arrancando";

    /**
     * Publica un JPEG nuevo y despierta a los que esperan. Toma el arreglo sin copiarlo: quien lo publica no debe
     * volver a escribirlo.
     */
    public void publicar(byte[] jpeg) {
        Objects.requireNonNull(jpeg, "jpeg");
        synchronized (candado) {
            numero++;
            frame = new Frame(numero, jpeg);
            candado.notifyAll();
        }
    }

    /**
     * Espera un frame con número mayor que {@code visto} (0 si no se ha visto ninguno) hasta {@code plazoMs}
     * milisegundos. Devuelve el más reciente, o {@code null} si vence el plazo.
     */
    public Frame esperarDespuesDe(long visto, long plazoMs) throws InterruptedException {
        long fin = System.nanoTime() + Math.min(Math.max(0, plazoMs), 1L << 40) * 1_000_000L; // sin desbordar
        synchronized (candado) {
            while (frame == null || frame.numero <= visto) {
                long restaNs = fin - System.nanoTime();
                if (restaNs <= 0) return null;
                candado.wait((restaNs + 999_999) / 1_000_000);
            }
            return frame;
        }
    }

    /** El frame actual sin esperar, o {@code null} si no hay. */
    public Frame ultimo() {
        synchronized (candado) {
            return frame;
        }
    }

    /** Deja de haber frame (cámara detenida o caída) y fija el estado: {@code /shot.jpg} vuelve a responder 503. */
    public void limpiar(String estado) {
        synchronized (candado) {
            frame = null;
            this.estado = estado;
        }
    }

    /** Texto para {@code /} y para el 503 de {@code /shot.jpg}: «capturando», «cámara detenida»… */
    public void estado(String texto) {
        synchronized (candado) {
            estado = texto;
        }
    }

    public String estado() {
        synchronized (candado) {
            return estado;
        }
    }

    /** Frames publicados desde que se creó (no baja con {@link #limpiar}). */
    public long numero() {
        synchronized (candado) {
            return numero;
        }
    }
}
