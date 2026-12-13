package vigia.nucleo;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 (de la biblioteca estándar) y su forma en hexadecimal. */
public final class Hashes {
    private Hashes() {}

    public static byte[] sha256(byte[] datos) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(datos);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hex(byte[] b) {
        char[] r = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            r[2 * i] = Character.forDigit((b[i] >> 4) & 0xF, 16);
            r[2 * i + 1] = Character.forDigit(b[i] & 0xF, 16);
        }
        return new String(r);
    }
}
