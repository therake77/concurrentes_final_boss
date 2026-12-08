package mainserver.wire;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Lee las primitivas escritas por {@link WireWriter}. Lanza IOException si la carga está truncada. */
public final class WireReader {
    private final DataInputStream in;
    private final int total;
    private final ByteArrayInputStream src;

    public WireReader(byte[] data) {
        this.src = new ByteArrayInputStream(data);
        this.in = new DataInputStream(src);
        this.total = data.length;
    }

    public int u8() throws IOException { return in.readUnsignedByte(); }
    public int u16() throws IOException { return in.readUnsignedShort(); }
    public long u32() throws IOException { return in.readInt() & 0xFFFFFFFFL; }
    public long u64() throws IOException { return in.readLong(); }

    public String str() throws IOException {
        int n = u16();
        return new String(take(n), StandardCharsets.UTF_8);
    }

    public byte[] bytes() throws IOException {
        long n = u32();
        if (n > remaining()) throw new IOException("bytes truncados: " + n + " > " + remaining());
        return take((int) n);
    }

    public int remaining() { return src.available(); }

    public int position() { return total - src.available(); }

    private byte[] take(int n) throws IOException {
        if (n > remaining()) throw new IOException("carga truncada");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }
}
