package mainserver.wire;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Construye cargas con las primitivas del protocolo: enteros big-endian,
 * cadena = u16 largo + UTF-8, bytes = u32 largo + datos.
 */
public final class WireWriter {
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(buf);

    public WireWriter u8(int v) { try { out.writeByte(v); } catch (IOException e) { throw new IllegalStateException(e); } return this; }
    public WireWriter u16(int v) { try { out.writeShort(v); } catch (IOException e) { throw new IllegalStateException(e); } return this; }
    public WireWriter u32(long v) { try { out.writeInt((int) v); } catch (IOException e) { throw new IllegalStateException(e); } return this; }
    public WireWriter u64(long v) { try { out.writeLong(v); } catch (IOException e) { throw new IllegalStateException(e); } return this; }

    public WireWriter str(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length > 0xFFFF) throw new IllegalArgumentException("cadena demasiado larga");
        u16(b.length);
        raw(b);
        return this;
    }

    public WireWriter bytes(byte[] b) {
        u32(b.length);
        raw(b);
        return this;
    }

    public WireWriter raw(byte[] b) {
        try { out.write(b); } catch (IOException e) { throw new IllegalStateException(e); }
        return this;
    }

    public byte[] toBytes() {
        return buf.toByteArray();
    }
}
