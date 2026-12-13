package consola.protocolo;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Lector estricto de cargas: cualquier truncamiento o byte sobrante lanza {@link ProtocoloException}. */
public final class Lec {
    private final ByteBuffer b;

    public Lec(byte[] datos) {
        this.b = ByteBuffer.wrap(datos); // big-endian por omisión
    }

    private void necesita(int n) throws ProtocoloException {
        if (b.remaining() < n) throw new ProtocoloException("carga truncada: faltan " + (n - b.remaining()) + " B");
    }

    public int u8() throws ProtocoloException {
        necesita(1);
        return b.get() & 0xFF;
    }

    public int u16() throws ProtocoloException {
        necesita(2);
        return b.getShort() & 0xFFFF;
    }

    public long u32() throws ProtocoloException {
        necesita(4);
        return b.getInt() & 0xFFFFFFFFL;
    }

    public long u64() throws ProtocoloException {
        necesita(8);
        return b.getLong();
    }

    public float f32() throws ProtocoloException {
        necesita(4);
        return b.getFloat();
    }

    public String str() throws ProtocoloException {
        int n = u16();
        necesita(n);
        byte[] raw = new byte[n];
        b.get(raw);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException e) {
            throw new ProtocoloException("str no es UTF-8 válido");
        }
    }

    public byte[] bytes() throws ProtocoloException {
        long n = u32();
        if (n > b.remaining()) throw new ProtocoloException("bytes truncado");
        byte[] raw = new byte[(int) n];
        b.get(raw);
        return raw;
    }

    public int restantes() {
        return b.remaining();
    }

    /** Exige que no sobren bytes (interfaces.md §1: una carga con bytes sobrantes es mal formada). */
    public void fin() throws ProtocoloException {
        if (b.hasRemaining()) throw new ProtocoloException("sobran " + b.remaining() + " B");
    }
}
