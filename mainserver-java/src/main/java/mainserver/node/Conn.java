package mainserver.node;

import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Una conexión TCP con tramas (protocolo-cable.md §1). Lee el hilo que la atiende; escribe un hilo propio que vacía
 * una cola, así quien envía (el aplicador, el motor) nunca se bloquea en la red.
 */
public final class Conn implements AutoCloseable {
    /** Largo fuera de rango: error de protocolo, se cierra la conexión (§1). */
    public static final class ProtocolError extends IOException {
        private static final long serialVersionUID = 1L;

        ProtocolError(String msg) {
            super(msg);
        }
    }

    private static final byte[] CLOSE = new byte[0];

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final Counters counters;
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private final Thread writer;
    private volatile boolean closed;
    private final String name;

    public Conn(Socket socket, Counters counters, String name) throws IOException {
        this.socket = socket;
        this.counters = counters;
        this.name = name;
        socket.setTcpNoDelay(true);
        this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 64 * 1024));
        this.out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
        this.writer = new Thread(this::writeLoop, "escritor-" + name);
        writer.setDaemon(true);
        writer.start();
    }

    /** Bloquea hasta leer una trama completa. {@link EOFException} si se cortó (una trama a medias se descarta). */
    public Frame read() throws IOException {
        int len = in.readInt();
        if (len < 1 || len > FrameCodec.MAX_PAYLOAD + 1) throw new ProtocolError("largo de trama inválido: " + len);
        int type = in.readUnsignedByte();
        byte[] payload = new byte[len - 1];
        in.readFully(payload);
        if (counters != null) counters.received(type);
        return new Frame(type, payload);
    }

    /** Encola una trama. No bloquea; si la conexión está cerrada, se descarta y devuelve {@code false}. */
    public boolean send(int type, byte[] payload) {
        if (closed) return false;
        if (payload.length > FrameCodec.MAX_PAYLOAD) throw new IllegalArgumentException("carga demasiado grande");
        if (counters != null) counters.sent(type);
        queue.add(FrameCodec.encode(type, payload));
        return true;
    }

    private void writeLoop() {
        try {
            while (true) {
                byte[] b = queue.take();
                if (b == CLOSE) break;
                out.write(b);
                // Junta lo que ya esté en cola antes de vaciar el búfer.
                byte[] next;
                while ((next = queue.poll()) != null) {
                    if (next == CLOSE) {
                        out.flush();
                        return;
                    }
                    out.write(next);
                }
                out.flush();
            }
            out.flush();
        } catch (IOException | InterruptedException e) {
            close();
        }
    }

    public boolean isClosed() {
        return closed;
    }

    public Socket socket() {
        return socket;
    }

    /** Cierra después de enviar lo que ya está en cola (por ejemplo, un {@code NODE_REJECT}). */
    public void closeAfterFlush() {
        if (closed) return;
        closed = true;
        queue.add(CLOSE);
        Thread t = new Thread(() -> {
            try {
                writer.join(2000);
            } catch (InterruptedException ignored) {
                // cerrando
            }
            closeSocket();
        }, "cierre-" + name);
        t.setDaemon(true);
        t.start();
    }

    /** Espera hasta {@code ms} a que se envíe lo encolado (para abortar después de un {@code NODE_REJECT}). */
    public void flushAndWait(long ms) {
        closeAfterFlush();
        try {
            writer.join(ms);
        } catch (InterruptedException ignored) {
            // abortando
        }
    }

    @Override
    public void close() {
        closed = true;
        queue.add(CLOSE);
        writer.interrupt();
        closeSocket();
    }

    private void closeSocket() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // ya cerrada
        }
    }

    @Override
    public String toString() {
        return name;
    }
}
