package vigia.nucleo;

import java.io.DataInputStream;
import java.io.IOException;

/** Trama {@code largo (u32) | tipo (u8) | carga}, con el largo contando el tipo (interfaces.md §1). */
public final class Trama {
    /** Carga máxima por trama: 1 MiB. */
    public static final int MAX_CARGA = 1 << 20;

    public final int tipo;
    public final byte[] carga;

    public Trama(int tipo, byte[] carga) {
        this.tipo = tipo;
        this.carga = carga;
    }

    /** Bytes exactos que viajan por el cable. */
    public static byte[] codificar(int tipo, byte[] carga) {
        if (carga.length > MAX_CARGA) throw new IllegalArgumentException("carga demasiado grande: " + carga.length);
        return new Escritor().u32(carga.length + 1L).u8(tipo).crudo(carga).aBytes();
    }

    /** Bloquea hasta leer una trama completa. */
    public static Trama leer(DataInputStream in) throws IOException {
        int largo = in.readInt();
        if (largo < 1 || largo > MAX_CARGA + 1) throw new IOException("largo de trama inválido: " + largo);
        int tipo = in.readUnsignedByte();
        byte[] carga = new byte[largo - 1];
        in.readFully(carga);
        return new Trama(tipo, carga);
    }
}
