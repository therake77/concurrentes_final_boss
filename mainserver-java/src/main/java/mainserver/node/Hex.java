package mainserver.node;

/** Hexadecimal en minúscula. */
public final class Hex {
    private Hex() {}

    private static final char[] D = "0123456789abcdef".toCharArray();

    public static String of(byte[] b) {
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            out[2 * i] = D[(b[i] >> 4) & 15];
            out[2 * i + 1] = D[b[i] & 15];
        }
        return new String(out);
    }

    public static byte[] parse(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte) ((Character.digit(s.charAt(2 * i), 16) << 4) | Character.digit(s.charAt(2 * i + 1), 16));
        return out;
    }
}
