package mainserver.node;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import mainserver.wire.WireWriter;

/** SHA-256 y hash encadenado del historial. Estaban en el StateMachine de Dog; son independientes del contenido. */
public final class Hashes {
    private Hashes() {}

    public static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code hᵢ = SHA-256(hᵢ₋₁ ‖ u64 i ‖ bytes entrada)} (protocolo-cable.md §5 de Dog). */
    public static byte[] chain(byte[] prev, long index, byte[] entry) {
        return sha256(new WireWriter().raw(prev).u64(index).bytes(entry).toBytes());
    }
}
