package mainserver.wire;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Lectura y escritura de tramas: {@code largo (4 bytes, big-endian) | tipo (1) | carga}.
 * El largo cuenta el tipo más la carga (1 + carga). Hecho a mano con DataOutputStream.
 */
public final class FrameCodec {
    /** Carga máxima por trama (1 MiB); los archivos viajan en trozos menores. */
    public static final int MAX_PAYLOAD = 1 << 20;

    private final DataInputStream in;
    private final DataOutputStream out;
    private final Object writeLock = new Object();

    public FrameCodec(InputStream in, OutputStream out) {
        this.in = new DataInputStream(in);
        this.out = new DataOutputStream(out);
    }

    /** Bloquea hasta leer una trama completa. Lanza EOFException si el otro lado cerró. */
    public Frame read() throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException e) {
            throw e;
        }
        if (len < 1 || len > MAX_PAYLOAD + 1) {
            throw new IOException("largo de trama inválido: " + len);
        }
        int type = in.readUnsignedByte();
        byte[] payload = new byte[len - 1];
        in.readFully(payload);
        return new Frame(type, payload);
    }

    /** Escribe una trama completa de forma atómica respecto a otros hilos que escriben. */
    public void write(Frame f) throws IOException {
        write(f.type, f.payload);
    }

    public void write(int type, byte[] payload) throws IOException {
        if (payload.length > MAX_PAYLOAD) {
            throw new IOException("carga demasiado grande: " + payload.length);
        }
        synchronized (writeLock) {
            out.writeInt(payload.length + 1);
            out.writeByte(type);
            out.write(payload);
            out.flush();
        }
    }

    /** Bytes exactos que viajan por el cable; sirve para los ejemplos en hexadecimal de docs/. */
    public static byte[] encode(int type, byte[] payload) {
        byte[] r = new byte[5 + payload.length];
        int len = payload.length + 1;
        r[0] = (byte) (len >>> 24);
        r[1] = (byte) (len >>> 16);
        r[2] = (byte) (len >>> 8);
        r[3] = (byte) len;
        r[4] = (byte) type;
        System.arraycopy(payload, 0, r, 5, payload.length);
        return r;
    }
}
