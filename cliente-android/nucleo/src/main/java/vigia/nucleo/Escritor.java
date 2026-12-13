package vigia.nucleo;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Construye cargas con las primitivas de interfaces.md §1. */
public final class Escritor {
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

    public Escritor u8(int v) {
        buf.write(v & 0xFF);
        return this;
    }

    public Escritor u16(int v) {
        return entero(v, 2);
    }

    public Escritor u32(long v) {
        return entero(v, 4);
    }

    public Escritor u64(long v) {
        return entero(v, 8);
    }

    public Escritor f32(float v) {
        return u32(Float.floatToIntBits(v));
    }

    public Escritor str(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length > 0xFFFF) throw new IllegalArgumentException("cadena demasiado larga");
        return u16(b.length).crudo(b);
    }

    public Escritor bytes(byte[] b) {
        return u32(b.length).crudo(b);
    }

    public Escritor crudo(byte[] b) {
        buf.write(b, 0, b.length);
        return this;
    }

    public byte[] aBytes() {
        return buf.toByteArray();
    }

    private Escritor entero(long v, int n) {
        for (int i = n - 1; i >= 0; i--) buf.write((int) (v >>> (8 * i)) & 0xFF);
        return this;
    }
}
