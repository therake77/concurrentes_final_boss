package mainserver;

/** Mini marco de pruebas: sin JUnit para no depender de librerías externas. */
public final class T {
    private T() {}
    public static int passed, failed;

    public interface Body { void run() throws Exception; }

    public static void test(String name, Body b) {
        try {
            b.run();
            passed++;
            System.out.println("  ok   " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("  FAIL " + name + ": " + t);
            t.printStackTrace(System.out);
        }
    }

    public static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void eq(Object exp, Object act) {
        if (exp == null ? act != null : !exp.equals(act)) throw new AssertionError("esperado <" + exp + "> pero fue <" + act + ">");
    }

    public static void eq(byte[] exp, byte[] act) {
        if (!java.util.Arrays.equals(exp, act)) throw new AssertionError("bytes distintos");
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    public static byte[] unhex(String s) {
        String h = s.replaceAll("\\s+", "");
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return out;
    }
}
