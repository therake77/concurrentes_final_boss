package exactitudn;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Calibración del umbral con pares de verificación (D-10, D-23, D-33): pares de fotos de la misma persona
 * y de personas distintas, elegidos al azar sin repetir. Un par se acepta si su similitud es mayor o igual
 * que tau.
 *
 * <ul>
 *   <li>TAR: fracción de pares de la misma persona aceptados (FRR = 1 - TAR).</li>
 *   <li>FAR: fracción de pares de personas distintas aceptados.</li>
 *   <li>Exactitud: (TAR + (1 - FAR)) / 2.</li>
 *   <li>EER: el error en el umbral donde FAR y FRR se igualan.</li>
 *   <li>AUC: probabilidad de que un par de la misma persona puntúe más que uno de personas distintas.</li>
 * </ul>
 * Los umbrales candidatos son los puntos medios entre similitudes consecutivas observadas, de modo que con
 * clases separables el umbral queda en el centro del margen. Si varios empatan, se toma el del medio.
 *
 * <p>Es cálculo de un solo hilo (unos miles de pares).
 */
public final class Calibracion {
    private Calibracion() {}

    /** Similitudes de los pares, cada arreglo ordenado de menor a mayor. */
    public record Pares(double[] mismos, double[] distintos) {
        public Pares {
            if (mismos.length == 0 || distintos.length == 0) {
                throw new IllegalArgumentException(
                        "la calibración necesita pares de la misma persona y de personas distintas");
            }
            mismos = mismos.clone();
            distintos = distintos.clone();
            Arrays.sort(mismos);
            Arrays.sort(distintos);
        }
    }

    public record Punto(double tau, double tar, double far) {
        public double exactitud() {
            return (tar + 1 - far) / 2;
        }

        public double error() {
            return (far + 1 - tar) / 2;
        }
    }

    public record Resultado(Punto mejor, Punto eer, Punto far1, Punto far01, double auc) {}

    public static Pares generar(Conjunto c, int cuantos, long semilla) {
        if (cuantos < 1) throw new IllegalArgumentException("pares: " + cuantos);
        Random azar = new Random(semilla);

        List<int[]> mismos = new ArrayList<>();
        for (int[] f : c.fotos) {
            for (int a = 0; a < f.length; a++) {
                for (int b = a + 1; b < f.length; b++) mismos.add(new int[] {f[a], f[b]});
            }
        }
        int nMismos = Math.min(cuantos, mismos.size());
        double[] positivos = new double[nMismos];
        for (int i = 0; i < nMismos; i++) {
            // Barajado parcial de Fisher-Yates: nMismos pares sin repetición.
            int j = i + azar.nextInt(mismos.size() - i);
            int[] par = mismos.set(j, mismos.get(i));
            positivos[i] = Conjunto.similitud(c.v[par[0]], c.v[par[1]]);
        }

        int total = c.totalFotos();
        int[] identidad = new int[total];
        long pares = (long) total * (total - 1) / 2;
        for (int id = 0; id < c.identidades(); id++) {
            for (int x : c.fotos[id]) identidad[x] = id;
        }
        long distintosPosibles = pares - mismos.size();
        List<Double> negativos = new ArrayList<>();
        if (distintosPosibles <= 2L * cuantos) {
            // Pocos datos: se enumeran todos y se barajan.
            List<int[]> todos = new ArrayList<>();
            for (int a = 0; a < total; a++) {
                for (int b = a + 1; b < total; b++) if (identidad[a] != identidad[b]) todos.add(new int[] {a, b});
            }
            java.util.Collections.shuffle(todos, azar);
            for (int[] p : todos.subList(0, Math.min(cuantos, todos.size()))) {
                negativos.add(Conjunto.similitud(c.v[p[0]], c.v[p[1]]));
            }
        } else {
            Set<Long> usados = new HashSet<>();
            while (negativos.size() < cuantos) {
                int a = azar.nextInt(total);
                int b = azar.nextInt(total);
                if (identidad[a] == identidad[b]) continue;
                long clave = (long) Math.min(a, b) * total + Math.max(a, b);
                if (usados.add(clave)) negativos.add(Conjunto.similitud(c.v[a], c.v[b]));
            }
        }
        return new Pares(positivos, negativos.stream().mapToDouble(Double::doubleValue).toArray());
    }

    /** Cuántos elementos de un arreglo ordenado son mayores o iguales que {@code x}. */
    private static int desde(double[] ordenado, double x) {
        int a = 0;
        int b = ordenado.length;
        while (a < b) {
            int m = (a + b) >>> 1;
            if (ordenado[m] < x) a = m + 1;
            else b = m;
        }
        return ordenado.length - a;
    }

    public static Punto en(Pares p, double tau) {
        return new Punto(tau, (double) desde(p.mismos, tau) / p.mismos.length,
                (double) desde(p.distintos, tau) / p.distintos.length);
    }

    public static Resultado calibrar(Pares p) {
        double[] todas = new double[p.mismos.length + p.distintos.length];
        System.arraycopy(p.mismos, 0, todas, 0, p.mismos.length);
        System.arraycopy(p.distintos, 0, todas, p.mismos.length, p.distintos.length);
        Arrays.sort(todas);

        List<Double> candidatos = new ArrayList<>();
        candidatos.add(todas[0] - 1e-6);
        for (int i = 1; i < todas.length; i++) {
            // Diferencias de redondeo no abren un candidato nuevo.
            if (todas[i] - todas[i - 1] > 1e-9) candidatos.add((todas[i] + todas[i - 1]) / 2);
        }
        candidatos.add(todas[todas.length - 1] + 1e-6);

        long mejorValor = Long.MIN_VALUE;
        List<Double> mejores = new ArrayList<>();
        double menorBrecha = Double.POSITIVE_INFINITY;
        List<Double> iguales = new ArrayList<>();
        Punto far1 = null;
        Punto far01 = null;
        for (double t : candidatos) {
            long aceptados = desde(p.mismos, t);
            long rechazados = p.distintos.length - desde(p.distintos, t);
            // Exactitud balanceada en enteros, para que los empates sean exactos.
            long valor = aceptados * p.distintos.length + rechazados * p.mismos.length;
            if (valor > mejorValor) {
                mejorValor = valor;
                mejores.clear();
            }
            if (valor == mejorValor) mejores.add(t);
            Punto q = en(p, t);
            double brecha = Math.abs(q.far() - (1 - q.tar()));
            if (brecha < menorBrecha - 1e-12) {
                menorBrecha = brecha;
                iguales.clear();
            }
            if (brecha <= menorBrecha + 1e-12) iguales.add(t);
            // Los candidatos van en orden creciente: el primero que cumple conserva más TAR.
            if (far1 == null && q.far() <= 0.01) far1 = q;
            if (far01 == null && q.far() <= 0.001) far01 = q;
        }
        return new Resultado(en(p, mejores.get(mejores.size() / 2)), en(p, iguales.get(iguales.size() / 2)),
                far1, far01, auc(p));
    }

    private static double auc(Pares p) {
        double suma = 0;
        for (double s : p.mismos) {
            int mayoresOIguales = desde(p.distintos, s);
            int mayores = desde(p.distintos, Math.nextUp(s));
            int menores = p.distintos.length - mayoresOIguales;
            suma += menores + 0.5 * (mayoresOIguales - mayores);
        }
        return suma / ((double) p.mismos.length * p.distintos.length);
    }
}
