package vigia.nucleo;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Lee las primitivas de interfaces.md §1: enteros big-endian, {@code str}, {@code bytes}, {@code sha}, {@code f32}. */
public final class Lector {
    private final byte[] b;
    private int pos;

    public Lector(byte[] b) {
        this.b = b;
    }

    public int u8() throws MalFormada {
        exigir(1);
        return b[pos++] & 0xFF;
    }

    public int u16() throws MalFormada {
        return (int) entero(2);
    }

    public long u32() throws MalFormada {
        return entero(4);
    }

    public long u64() throws MalFormada {
        return entero(8);
    }

    public float f32() throws MalFormada {
        return Float.intBitsToFloat((int) u32());
    }

    public String str() throws MalFormada {
        int n = u16();
        exigir(n);
        try {
            String s = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, pos, n)).toString();
            pos += n;
            return s;
        } catch (CharacterCodingException e) {
            throw new MalFormada("str con UTF-8 inválido");
        }
    }

    public byte[] bytes() throws MalFormada {
        long n = u32();
        if (n > restante()) throw new MalFormada("bytes truncados");
        return crudo((int) n);
    }

    /** {@code bytes} de exactamente 32 B. */
    public byte[] sha() throws MalFormada {
        byte[] s = bytes();
        if (s.length != 32) throw new MalFormada("un sha mide 32 bytes, no " + s.length);
        return s;
    }

    public byte[] crudo(int n) throws MalFormada {
        exigir(n);
        byte[] r = new byte[n];
        System.arraycopy(b, pos, r, 0, n);
        pos += n;
        return r;
    }

    public int restante() {
        return b.length - pos;
    }

    /** Falla si sobran bytes. */
    public void fin() throws MalFormada {
        if (pos != b.length) throw new MalFormada("sobran " + (b.length - pos) + " bytes");
    }

    private long entero(int n) throws MalFormada {
        exigir(n);
        long v = 0;
        for (int i = 0; i < n; i++) v = (v << 8) | (b[pos++] & 0xFF);
        return v;
    }

    private void exigir(int n) throws MalFormada {
        if (n < 0 || b.length - pos < n) throw new MalFormada("carga truncada");
    }
}
