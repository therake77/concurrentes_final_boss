package mainserver.pasarela;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Último frame de una cámara para la pasarela (como {@code UltimoFrame} del celular): lo publica el hilo lector de
 * la cámara y lo leen los hilos HTTP de sus espectadores. Solo se guarda el más reciente; quien lee tarde se salta
 * los intermedios.
 *
 * <p><b>Candado:</b> {@code candado} protege el frame, el contador, el motivo y {@code cerrado}. Dos condiciones:
 * {@code nuevo} (llegó un frame o se cerró) para quien espera un frame, y {@code cierre} (solo se cerró) para quien
 * ya tiene un frame listo y espera su turno según los fps: así no lo despierta cada frame de una cámara rápida.
 */
final class FrameReciente {
    /** Un frame publicado. El arreglo no se copia ni se modifica. */
    static final class Frame {
        final long numero;
        final byte[] jpeg;
        final long llegadaNs;
        private volatile byte[] parte;

        Frame(long numero, byte[] jpeg, long llegadaNs) {
            this.numero = numero;
            this.jpeg = jpeg;
            this.llegadaNs = llegadaNs;
        }

        /**
         * La parte MJPEG lista para enviar, igual para todos los espectadores: se arma una vez (si dos hilos la
         * arman a la vez, ambos obtienen los mismos bytes).
         */
        byte[] parte() {
            byte[] p = parte;
            if (p == null) {
                byte[] cab = ("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpeg.length + "\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII);
                p = new byte[cab.length + jpeg.length + 2];
                System.arraycopy(cab, 0, p, 0, cab.length);
                System.arraycopy(jpeg, 0, p, cab.length, jpeg.length);
                p[p.length - 2] = '\r';
                p[p.length - 1] = '\n';
                parte = p;
            }
            return p;
        }
    }

    private final ReentrantLock candado = new ReentrantLock();
    private final Condition nuevo = candado.newCondition();
    private final Condition cierre = candado.newCondition();
    private Frame frame;
    private long numero;
    private String motivo = "conectando con la cámara";
    private boolean cerrado;

    void publicar(byte[] jpeg) {
        candado.lock();
        try {
            if (cerrado) return;
            numero++;
            frame = new Frame(numero, jpeg, System.nanoTime());
            nuevo.signalAll();
        } finally {
            candado.unlock();
        }
    }

    /** Por qué no hay frames (para el 503 {@code sin señal: <motivo>}). */
    void motivo(String m) {
        candado.lock();
        try {
            if (!cerrado) motivo = m;
        } finally {
            candado.unlock();
        }
    }

    String motivo() {
        candado.lock();
        try {
            return motivo;
        } finally {
            candado.unlock();
        }
    }

    /** No habrá más frames: despierta a todos los que esperan. Idempotente. */
    void cerrar(String m) {
        candado.lock();
        try {
            if (cerrado) return;
            cerrado = true;
            motivo = m;
            nuevo.signalAll();
            cierre.signalAll();
        } finally {
            candado.unlock();
        }
    }

    /**
     * El frame más reciente con número mayor que {@code visto} y llegado en o después de {@code minLlegadaNs},
     * entregado no antes de {@code noAntesDeNs}. Espera un frame así hasta {@code finNs}. Devuelve {@code null} si
     * vence {@code finNs} sin frame o si se cerró. Los instantes son de {@link System#nanoTime()}.
     */
    Frame esperar(long visto, long minLlegadaNs, long noAntesDeNs, long finNs) throws InterruptedException {
        candado.lock();
        try {
            while (true) {
                if (cerrado) return null;
                long ahora = System.nanoTime();
                Frame f = frame;
                boolean listo = f != null && f.numero > visto && f.llegadaNs - minLlegadaNs >= 0;
                if (listo) {
                    if (ahora - noAntesDeNs >= 0) return f;
                    cierre.awaitNanos(noAntesDeNs - ahora);
                } else {
                    if (ahora - finNs >= 0) return null;
                    nuevo.awaitNanos(finNs - ahora);
                }
            }
        } finally {
            candado.unlock();
        }
    }

    static long ms(long ms) {
        return TimeUnit.MILLISECONDS.toNanos(ms);
    }
}
