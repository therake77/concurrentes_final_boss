package consenso;

import java.util.Arrays;
import java.util.Locale;

/**
 * Cuentas de las métricas (D-20). Funciones puras, sin estado.
 *
 * <p>Percentil: rango más cercano ({@code nearest-rank}): con {@code n} valores ordenados, el percentil
 * {@code p} es el valor de posición {@code ceil(p/100 × n)} (desde 1). No interpola: es siempre una latencia
 * realmente observada.
 */
public final class Estadisticas {
    private Estadisticas() {}

    /** Percentil {@code p} (0 &lt; p ≤ 100) de valores YA ordenados de menor a mayor. NaN si no hay valores. */
    public static double percentilOrdenado(long[] ordenados, int n, double p) {
        if (n <= 0) return Double.NaN;
        if (!(p > 0 && p <= 100)) throw new IllegalArgumentException("p debe estar en (0, 100]: " + p);
        int rango = (int) Math.ceil(p / 100.0 * n);
        if (rango < 1) rango = 1;
        if (rango > n) rango = n;
        return ordenados[rango - 1];
    }

    /** Ordena una copia de los primeros {@code n} valores y devuelve el percentil. */
    public static double percentil(long[] valores, int n, double p) {
        long[] c = Arrays.copyOf(valores, n);
        Arrays.sort(c);
        return percentilOrdenado(c, n, p);
    }

    /** Transacciones confirmadas por segundo. NaN si no hay tiempo transcurrido. */
    public static double throughput(long confirmadas, double segundos) {
        if (!(segundos > 0)) return Double.NaN;
        return confirmadas / segundos;
    }

    /**
     * Proyección del tiempo para la carga completa (D-20): {@code carga total ÷ throughput parcial}, en
     * segundos. Es una ESTIMACIÓN, no una medida: supone que el ritmo parcial se mantendría. NaN si no se confirmó
     * nada.
     */
    public static double proyeccionSegundos(long cargaTotal, long confirmadas, double segundosTranscurridos) {
        double t = throughput(confirmadas, segundosTranscurridos);
        if (!(t > 0)) return Double.NaN;
        return cargaTotal / t;
    }

    /** Nanosegundos a milisegundos. */
    public static double ms(double ns) {
        return ns / 1_000_000.0;
    }

    /** Número con punto decimal y {@code dec} decimales, o {@code n/d} si no es finito. */
    public static String num(double v, int dec) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "n/d";
        return String.format(Locale.ROOT, "%." + dec + "f", v);
    }

    /** Duración legible: {@code 83.2 s (1 min 23 s)}. */
    public static String duracion(double segundos) {
        if (Double.isNaN(segundos) || Double.isInfinite(segundos)) return "n/d";
        String base = num(segundos, 1) + " s";
        if (segundos < 120) return base;
        long s = Math.round(segundos);
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long r = s % 60;
        StringBuilder b = new StringBuilder(base).append(" (");
        if (h > 0) b.append(h).append(" h ");
        b.append(m).append(" min ").append(r).append(" s)");
        return b.toString();
    }
}
