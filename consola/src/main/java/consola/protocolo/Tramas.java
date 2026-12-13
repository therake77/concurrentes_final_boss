package consola.protocolo;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Lectura y escritura de tramas {@code u32 largo | u8 tipo | carga (largo-1 B)} sobre un socket (interfaces.md §1).
 *
 * <p>Hilos: {@link #leer()} lo usa un solo hilo lector; {@link #escribir} puede llamarse desde varios y
 * {@code candadoEscritura} hace atómica cada trama (protege el {@code DataOutputStream}, nada más).
 */
public final class Tramas {
    /** Carga máxima: 1 MiB. */
    public static final int CARGA_MAX = 1 << 20;

    private final DataInputStream in;
    private final DataOutputStream out;
    private final Object candadoEscritura = new Object();

    public Tramas(InputStream in, OutputStream out) {
        this.in = new DataInputStream(in);
        this.out = new DataOutputStream(out);
    }

    /** Bloquea hasta leer una trama; un largo 0 o mayor que 1 MiB + 1 es un error (cierra la conexión). */
    public Trama leer() throws IOException {
        int largo = in.readInt();
        if (largo < 1 || largo > CARGA_MAX + 1) throw new ProtocoloException("largo de trama inválido: " + largo);
        int tipo = in.readUnsignedByte();
        byte[] carga = new byte[largo - 1];
        in.readFully(carga);
        return new Trama(tipo, carga);
    }

    public void escribir(int tipo, byte[] carga) throws IOException {
        if (carga.length > CARGA_MAX) throw new ProtocoloException("carga demasiado grande: " + carga.length);
        synchronized (candadoEscritura) {
            out.writeInt(carga.length + 1);
            out.writeByte(tipo);
            out.write(carga);
            out.flush();
        }
    }

    public void escribir(Mensaje m) throws IOException {
        escribir(m.tipo(), m.carga());
    }

    /** Bytes exactos que viajan por el cable (para los ejemplos en hexadecimal de las pruebas). */
    public static byte[] codificar(int tipo, byte[] carga) {
        byte[] r = new byte[5 + carga.length];
        int largo = carga.length + 1;
        r[0] = (byte) (largo >>> 24);
        r[1] = (byte) (largo >>> 16);
        r[2] = (byte) (largo >>> 8);
        r[3] = (byte) largo;
        r[4] = (byte) tipo;
        System.arraycopy(carga, 0, r, 5, carga.length);
        return r;
    }
}
