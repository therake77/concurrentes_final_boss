package mainserver.pasarela;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Un túnel (docs/pasarela-web.md §5): conexión TCP de la pasarela a un puerto de un nodo, atada a un flujo SSE.
 * Un hilo (el lector del nodo) corta las tramas por su {@code largo} y las envía como eventos {@code trama}; los
 * POST escriben al nodo bajo {@link #escritura}; el hilo HTTP original vigila el cierre del SSE.
 */
final class Tunel {
    /** Largo máximo de una trama: tipo (1) más carga de hasta 1 MiB. */
    static final long LARGO_MAX = 1048577;

    private final Pasarela pasarela;
    final String id;
    private final Socket nodo;
    private final Socket http;
    private final OutputStream nodoOut;
    private final OutputStream sseOut;
    private final int heartbeatMs;

    private final AtomicBoolean cerrado = new AtomicBoolean();
    /** Un POST entero y luego el otro, nunca mezclados. */
    private final ReentrantLock escritura = new ReentrantLock();
    /** Serializa lo que se escribe en el SSE (tramas, latidos, cerrado). */
    private final ReentrantLock sse = new ReentrantLock();
    private volatile long ultimoEnvio = System.nanoTime();

    Tunel(Pasarela pasarela, String id, Socket nodo, Socket http, int heartbeatMs) throws IOException {
        this.pasarela = pasarela;
        this.id = id;
        this.nodo = nodo;
        this.http = http;
        this.nodoOut = nodo.getOutputStream();
        this.sseOut = http.getOutputStream();
        this.heartbeatMs = heartbeatMs;
    }

    boolean estaCerrado() {
        return cerrado.get();
    }

    /** Escribe bytes en el SSE y vacía el búfer; si falla, el navegador se fue y el túnel se cierra. */
    boolean enviarSse(byte[] bytes) {
        sse.lock();
        try {
            sseOut.write(bytes);
            sseOut.flush();
            ultimoEnvio = System.nanoTime();
            return true;
        } catch (IOException e) {
            cerrar(null);
            return false;
        } finally {
            sse.unlock();
        }
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    /** Cabeceras SSE y evento {@code abierto}. */
    boolean abrirSse() {
        return enviarSse(ascii("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\n"
                + "Connection: close\r\nX-Accel-Buffering: no\r\n\r\n"
                + "event: abierto\ndata: " + id + "\n\n"));
    }

    void iniciarLector() {
        Thread t = new Thread(this::leerDelNodo, "tunel-" + id.substring(0, 8));
        t.setDaemon(true);
        t.start();
    }

    /**
     * Hilo del túnel: lee del nodo, corta las tramas con la regla de protocolo-cable.md §1 y las emite en orden.
     * El plazo de lectura del socket hace de reloj del latido.
     */
    private void leerDelNodo() {
        byte[] acc = new byte[64 * 1024];
        int len = 0;
        byte[] chunk = new byte[64 * 1024];
        Base64.Encoder b64 = Base64.getEncoder();
        try {
            InputStream in = nodo.getInputStream();
            while (!cerrado.get()) {
                long falta = heartbeatMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - ultimoEnvio);
                if (falta <= 0) {
                    if (!enviarSse(ascii(": latido\n\n"))) return;
                    continue;
                }
                nodo.setSoTimeout((int) Math.min(falta, Integer.MAX_VALUE));
                int n;
                try {
                    n = in.read(chunk);
                } catch (SocketTimeoutException e) {
                    continue; // toca latido
                }
                if (n < 0) {
                    cerrar("nodo"); // una trama truncada se descarta entera
                    return;
                }
                if (len + n > acc.length) {
                    byte[] mayor = new byte[Math.max(acc.length * 2, len + n)];
                    System.arraycopy(acc, 0, mayor, 0, len);
                    acc = mayor;
                }
                System.arraycopy(chunk, 0, acc, len, n);
                len += n;
                int pos = 0;
                while (len - pos >= 4) {
                    long largo = ((acc[pos] & 0xFFL) << 24) | ((acc[pos + 1] & 0xFFL) << 16)
                            | ((acc[pos + 2] & 0xFFL) << 8) | (acc[pos + 3] & 0xFFL);
                    if (largo < 1 || largo > LARGO_MAX) {
                        cerrar("protocolo");
                        return;
                    }
                    int total = (int) (4 + largo);
                    if (len - pos < total) break;
                    byte[] trama = java.util.Arrays.copyOfRange(acc, pos, pos + total);
                    pos += total;
                    byte[] evento = ascii("event: trama\ndata: " + b64.encodeToString(trama) + "\n\n");
                    if (!enviarSse(evento)) return;
                }
                if (pos > 0) {
                    System.arraycopy(acc, pos, acc, 0, len - pos);
                    len -= pos;
                }
            }
        } catch (IOException e) {
            cerrar("nodo");
        }
    }

    /**
     * Escribe un cuerpo ya validado al nodo, con plazo. Lanza 404 si el túnel se cerró, 504 si tardó más que el
     * plazo y 502 si el nodo se cayó; en los dos últimos casos el túnel se cierra con el motivo {@code escritura}.
     */
    void escribir(byte[] cuerpo, int plazoMs, ScheduledExecutorService reloj) throws HttpError {
        escritura.lock();
        try {
            if (cerrado.get()) throw new HttpError(404, "túnel cerrado");
            // 0 = escribiendo, 1 = terminó, 2 = venció el plazo
            AtomicInteger estado = new AtomicInteger();
            ScheduledFuture<?> plazo = null;
            if (plazoMs > 0) {
                plazo = reloj.schedule(() -> {
                    if (estado.compareAndSet(0, 2)) cerrar("escritura"); // cierra el socket y libera la escritura
                }, plazoMs, TimeUnit.MILLISECONDS);
            }
            boolean fallo = false;
            try {
                nodoOut.write(cuerpo);
                nodoOut.flush();
            } catch (IOException e) {
                fallo = true;
            }
            if (plazo != null) plazo.cancel(false);
            boolean vencio = !estado.compareAndSet(0, 1);
            if (vencio) throw new HttpError(504, "el nodo no aceptó los bytes a tiempo");
            if (fallo) {
                cerrar("escritura");
                throw new HttpError(502, "se cayó la conexión con el nodo");
            }
        } finally {
            escritura.unlock();
        }
    }

    /**
     * Cierra el túnel una sola vez: lo olvida, cierra el socket del nodo, avisa con {@code cerrado <motivo>} si
     * el SSE sigue abierto (motivo no nulo) y cierra la conexión SSE.
     */
    void cerrar(String motivo) {
        if (!cerrado.compareAndSet(false, true)) return;
        pasarela.olvidar(this);
        try {
            nodo.close();
        } catch (IOException ignorada) {
            // ya cerrado
        }
        if (motivo != null) {
            try {
                if (sse.tryLock(1, TimeUnit.SECONDS)) {
                    try {
                        sseOut.write(ascii("event: cerrado\ndata: " + motivo + "\n\n"));
                        sseOut.flush();
                    } catch (IOException ignorada) {
                        // el navegador ya no está
                    } finally {
                        sse.unlock();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            http.close();
        } catch (IOException ignorada) {
            // ya cerrado
        }
    }
}
