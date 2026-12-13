package mainserver.node;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Lector estricto de las primitivas de protocolo-cable.md §2. A diferencia de {@code mainserver.wire.WireReader}, un
 * {@code str} con UTF-8 inválido es un error (maquina-estados.md §3, pasos 1 y 5), y {@link #end()} exige que no
 * sobren bytes.
 */
public final class In {
    /** La carga no se puede decodificar exacta. */
    public static final class Malformed extends IOException {
        private static final long serialVersionUID = 1L;

        public Malformed(String msg) {
            super(msg);
        }
    }

    private final byte[] b;
    private int pos;

    public In(byte[] b) {
        this.b = b;
    }

    public int u8() throws Malformed {
        need(1);
        return b[pos++] & 0xFF;
    }

    public int u16() throws Malformed {
        need(2);
        int v = ((b[pos] & 0xFF) << 8) | (b[pos + 1] & 0xFF);
        pos += 2;
        return v;
    }

    public long u32() throws Malformed {
        need(4);
        long v = ((long) (b[pos] & 0xFF) << 24) | ((b[pos + 1] & 0xFF) << 16) | ((b[pos + 2] & 0xFF) << 8)
                | (b[pos + 3] & 0xFF);
        pos += 4;
        return v;
    }

    public long u64() throws Malformed {
        need(8);
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[pos + i] & 0xFF);
        pos += 8;
        return v;
    }

    public String str() throws Malformed {
        int n = u16();
        need(n);
        try {
            String s = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, pos, n)).toString();
            pos += n;
            return s;
        } catch (CharacterCodingException e) {
            throw new Malformed("str con UTF-8 inválido");
        }
    }

    public byte[] bytes() throws Malformed {
        long n = u32();
        if (n > remaining()) throw new Malformed("bytes truncados");
        byte[] out = new byte[(int) n];
        System.arraycopy(b, pos, out, 0, (int) n);
        pos += (int) n;
        return out;
    }

    /** Lee {@code n} bytes crudos. */
    public byte[] raw(int n) throws Malformed {
        need(n);
        byte[] out = new byte[n];
        System.arraycopy(b, pos, out, 0, n);
        pos += n;
        return out;
    }

    public int remaining() {
        return b.length - pos;
    }

    /** Falla si sobran bytes. */
    public void end() throws Malformed {
        if (pos != b.length) throw new Malformed("sobran " + (b.length - pos) + " bytes");
    }

    private void need(int n) throws Malformed {
        if (n < 0 || b.length - pos < n) throw new Malformed("carga truncada");
    }
}
