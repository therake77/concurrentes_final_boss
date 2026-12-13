package consola.protocolo;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Escritor de cargas (interfaces.md §1): enteros sin signo big-endian, {@code str} = u16 largo + UTF-8. */
public final class Esc {
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(buf);

    public Esc u8(int v) {
        if (v < 0 || v > 0xFF) throw new IllegalArgumentException("u8 fuera de rango: " + v);
        try {
            out.writeByte(v);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return this;
    }

    public Esc u16(int v) {
        if (v < 0 || v > 0xFFFF) throw new IllegalArgumentException("u16 fuera de rango: " + v);
        try {
            out.writeShort(v);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return this;
    }

    public Esc u32(long v) {
        if (v < 0 || v > 0xFFFFFFFFL) throw new IllegalArgumentException("u32 fuera de rango: " + v);
        try {
            out.writeInt((int) v);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return this;
    }

    /** u64: se acepta cualquier {@code long} y se escribe como sin signo. */
    public Esc u64(long v) {
        try {
            out.writeLong(v);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return this;
    }

    public Esc f32(float v) {
        try {
            out.writeFloat(v);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return this;
    }

    public Esc str(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length > 0xFFFF) throw new IllegalArgumentException("str de más de 65535 B");
        u16(b.length);
        buf.write(b, 0, b.length);
        return this;
    }

    public Esc bytes(byte[] b) {
        u32(b.length);
        buf.write(b, 0, b.length);
        return this;
    }

    public int largo() {
        return buf.size();
    }

    public byte[] aBytes() {
        return buf.toByteArray();
    }
}
