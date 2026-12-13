package consola;

import java.util.Arrays;

/** Mini marco de pruebas (sin JUnit): cuenta aciertos y fallos e imprime los fallos. */
public final class T {
    private T() {}

    static int ok, mal;

    public interface Cuerpo {
        void correr() throws Exception;
    }

    public static void prueba(String nombre, Cuerpo c) {
        try {
            c.correr();
            ok++;
            System.out.println("  ok    " + nombre);
        } catch (Throwable t) {
            mal++;
            System.out.println("  FALLA " + nombre + ": " + t);
            if (!(t instanceof AssertionError)) t.printStackTrace(System.out);
        }
    }

    public static void verdad(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    public static void igual(Object esperado, Object real, String msg) {
        boolean eq = esperado instanceof byte[] a && real instanceof byte[] b ? Arrays.equals(a, b) : String.valueOf(esperado).equals(String.valueOf(real));
        if (!eq) throw new AssertionError(msg + ": esperado <" + esperado + "> y fue <" + real + ">");
    }

    public static void lanza(Class<? extends Throwable> tipo, Cuerpo c, String msg) {
        try {
            c.correr();
        } catch (Throwable t) {
            if (tipo.isInstance(t)) return;
            throw new AssertionError(msg + ": se esperaba " + tipo.getSimpleName() + " y salió " + t);
        }
        throw new AssertionError(msg + ": se esperaba " + tipo.getSimpleName() + " y no salió nada");
    }

    public static byte[] hex(String h) {
        String s = h.replace(" ", "");
        byte[] r = new byte[s.length() / 2];
        for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return r;
    }

    public static String aHex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    public static int resumen() {
        System.out.println("\n" + ok + " pruebas bien, " + mal + " con falla");
        return mal == 0 ? 0 : 1;
    }

    /** Espera una condición hasta {@code ms} milisegundos. */
    public static void esperar(java.util.function.BooleanSupplier c, long ms, String que) throws InterruptedException {
        long fin = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < fin) {
            if (c.getAsBoolean()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("no se cumplió a tiempo: " + que);
    }
}
