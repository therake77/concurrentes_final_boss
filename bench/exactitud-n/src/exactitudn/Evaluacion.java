package exactitudn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Protocolo de evaluación de D-10: galería de n personas, cada una con un prototipo hecho con k fotos de
 * alta; sondas conocidas = las demás fotos de esas personas; sondas desconocidas = fotos de personas que
 * no están en la galería. Una sonda se asigna a la persona de la galería más parecida si la similitud es
 * mayor o igual que tau (glosario: "similitud mínima para aceptar"); si no, queda como desconocida.
 *
 * <p>Métricas (cada una es una fracción de 0 a 1, calculada por repetición):
 * <ul>
 *   <li>IC, identificación correcta: sondas conocidas aceptadas como su propia identidad.</li>
 *   <li>CONF, confusión entre personas: sondas conocidas aceptadas como otra identidad.</li>
 *   <li>FR, falso rechazo: sondas conocidas que quedan como desconocidas. IC + CONF + FR = 1.</li>
 *   <li>FA, falsa aceptación: sondas desconocidas aceptadas como alguien de la galería.</li>
 *   <li>RANGO1: sondas conocidas cuya persona más parecida es la correcta, sin mirar tau.</li>
 *   <li>BAL, exactitud balanceada: (IC + (1 - FA)) / 2. Conocidos y desconocidos pesan igual, no importa
 *       cuántas sondas haya de cada clase.</li>
 * </ul>
 *
 * <p>Repeticiones: cada una usa su propia semilla para elegir las identidades desconocidas, el orden en
 * que las demás entran a la galería y qué k fotos son de alta. Dentro de una repetición las galerías están
 * anidadas (la de n = 5 está contenida en la de n = 10), las fotos de alta de una persona y las sondas
 * desconocidas son las mismas para todo n: entre un n y otro solo cambia el tamaño de la galería.
 *
 * <p>Hilos: un grupo {@code calculo-N}, una tarea por par (repetición, n). Sin candados: las entradas son
 * de solo lectura y cada tarea escribe solo su casilla de los arreglos de resultado; el hilo principal las
 * lee después de {@code Future.get()}, que garantiza que ve esas escrituras. El resultado no depende del
 * número de hilos.
 */
public final class Evaluacion {
    private Evaluacion() {}

    public static final int IC = 0;
    public static final int CONF = 1;
    public static final int FR = 2;
    public static final int FA = 3;
    public static final int RANGO1 = 4;
    public static final int BAL = 5;
    public static final int METRICAS = 6;
    public static final String[] NOMBRES = {"ic", "confusion", "falso_rechazo", "falsa_aceptacion", "rango1", "balanceada"};

    public static final class Parametros {
        public int k = 5;
        /** Tamaños de galería; los que no quepan en los datos se omiten. */
        public int[] n = {2, 5, 10, 20, 50, 100, 150};
        public int repeticiones = 30;
        public long semilla = 1;
        /** Identidades reservadas como desconocidas; -1 = la cuarta parte del total. */
        public int desconocidos = -1;
        public double[] taus = {0.5};
        public int hilos = Runtime.getRuntime().availableProcessors();
    }

    public static final class Resultado {
        public final int[] n;
        public final int[] nOmitidos;
        public final double[] taus;
        public final int desconocidos;
        /** {@code valor[iN][repetición][iTau][métrica]}. */
        public final double[][][][] valor;
        public final int[][] sondasConocidas;
        public final int[][] sondasDesconocidas;

        Resultado(int[] n, int[] nOmitidos, double[] taus, int desconocidos, int repeticiones) {
            this.n = n;
            this.nOmitidos = nOmitidos;
            this.taus = taus;
            this.desconocidos = desconocidos;
            valor = new double[n.length][repeticiones][][];
            sondasConocidas = new int[n.length][repeticiones];
            sondasDesconocidas = new int[n.length][repeticiones];
        }

        public int repeticiones() {
            return valor[0].length;
        }

        public double media(int iN, int iTau, int metrica) {
            double s = 0;
            for (double[][] rep : valor[iN]) s += rep[iTau][metrica];
            return s / valor[iN].length;
        }

        /** Desviación estándar muestral (n - 1) entre repeticiones; 0 con una sola. */
        public double desviacion(int iN, int iTau, int metrica) {
            int r = valor[iN].length;
            if (r < 2) return 0;
            double m = media(iN, iTau, metrica);
            double s = 0;
            for (double[][] rep : valor[iN]) {
                double d = rep[iTau][metrica] - m;
                s += d * d;
            }
            return Math.sqrt(s / (r - 1));
        }
    }

    /** Lo que sale de comparar las sondas con una galería, antes de aplicar ningún umbral. */
    public static final class Comparacion {
        /** Mejor similitud de cada sonda conocida contra la galería. */
        public final double[] conocida;
        /** Si la persona más parecida a cada sonda conocida es la suya. */
        public final boolean[] acertada;
        /** Mejor similitud de cada sonda desconocida. */
        public final double[] desconocida;

        public Comparacion(double[] conocida, boolean[] acertada, double[] desconocida) {
            this.conocida = conocida;
            this.acertada = acertada;
            this.desconocida = desconocida;
        }

        /** Las métricas de esta comparación con el umbral {@code tau}, en el orden de las constantes. */
        public double[] metricas(double tau) {
            int ic = 0;
            int conf = 0;
            int fr = 0;
            int rango1 = 0;
            for (int i = 0; i < conocida.length; i++) {
                if (acertada[i]) rango1++;
                if (conocida[i] < tau) fr++;
                else if (acertada[i]) ic++;
                else conf++;
            }
            int fa = 0;
            for (double s : desconocida) if (s >= tau) fa++;
            double[] m = new double[METRICAS];
            m[IC] = (double) ic / conocida.length;
            m[CONF] = (double) conf / conocida.length;
            m[FR] = (double) fr / conocida.length;
            m[FA] = (double) fa / desconocida.length;
            m[RANGO1] = (double) rango1 / conocida.length;
            m[BAL] = (m[IC] + 1 - m[FA]) / 2;
            return m;
        }
    }

    /**
     * @param prototipos uno por persona de la galería
     * @param verdadero para cada sonda conocida, la posición de su persona en {@code prototipos}
     */
    public static Comparacion comparar(float[][] prototipos, float[][] conocidas, int[] verdadero,
            float[][] desconocidas) {
        double[] mejorConocida = new double[conocidas.length];
        boolean[] acertada = new boolean[conocidas.length];
        for (int i = 0; i < conocidas.length; i++) {
            double mejor = Double.NEGATIVE_INFINITY;
            int quien = -1;
            for (int g = 0; g < prototipos.length; g++) {
                double s = Conjunto.similitud(conocidas[i], prototipos[g]);
                // En un empate gana la primera de la galería.
                if (s > mejor) {
                    mejor = s;
                    quien = g;
                }
            }
            mejorConocida[i] = mejor;
            acertada[i] = quien == verdadero[i];
        }
        double[] mejorDesconocida = new double[desconocidas.length];
        for (int i = 0; i < desconocidas.length; i++) {
            double mejor = Double.NEGATIVE_INFINITY;
            for (float[] p : prototipos) mejor = Math.max(mejor, Conjunto.similitud(desconocidas[i], p));
            mejorDesconocida[i] = mejor;
        }
        return new Comparacion(mejorConocida, acertada, mejorDesconocida);
    }

    /** Reparto de una repetición. */
    static final class Particion {
        /** Identidades en el orden en que entran a la galería: la de tamaño n son las n primeras. */
        final int[] candidatas;
        final int[] desconocidas;
        /** Fotos de cada identidad barajadas: las k primeras son las de alta. */
        final int[][] orden;

        Particion(int[] candidatas, int[] desconocidas, int[][] orden) {
            this.candidatas = candidatas;
            this.desconocidas = desconocidas;
            this.orden = orden;
        }
    }

    static Particion particionar(Conjunto c, int k, int desconocidos, long semilla) {
        Random azar = new Random(semilla);
        List<Integer> elegibles = new ArrayList<>();
        List<Integer> soloDesconocidas = new ArrayList<>();
        // Para estar en la galería hacen falta k fotos de alta y al menos una sonda.
        for (int i = 0; i < c.identidades(); i++) (c.fotos[i].length > k ? elegibles : soloDesconocidas).add(i);
        Collections.shuffle(elegibles, azar);
        Collections.shuffle(soloDesconocidas, azar);
        List<Integer> fuera = new ArrayList<>(soloDesconocidas.subList(0, Math.min(desconocidos, soloDesconocidas.size())));
        while (fuera.size() < desconocidos && !elegibles.isEmpty()) fuera.add(elegibles.remove(elegibles.size() - 1));
        int[][] orden = new int[c.identidades()][];
        for (int i = 0; i < orden.length; i++) {
            List<Integer> f = new ArrayList<>();
            for (int x : c.fotos[i]) f.add(x);
            Collections.shuffle(f, azar);
            orden[i] = f.stream().mapToInt(Integer::intValue).toArray();
        }
        return new Particion(elegibles.stream().mapToInt(Integer::intValue).toArray(),
                fuera.stream().mapToInt(Integer::intValue).toArray(), orden);
    }

    /** Galería de las n primeras candidatas de la partición contra sus sondas. */
    static Comparacion comparar(Conjunto c, Particion p, int k, int n) {
        float[][] prototipos = new float[n][];
        List<float[]> conocidas = new ArrayList<>();
        List<Integer> verdadero = new ArrayList<>();
        for (int g = 0; g < n; g++) {
            int[] fotos = p.orden[p.candidatas[g]];
            int[] alta = new int[k];
            System.arraycopy(fotos, 0, alta, 0, k);
            prototipos[g] = Conjunto.prototipo(c.v, alta);
            for (int i = k; i < fotos.length; i++) {
                conocidas.add(c.v[fotos[i]]);
                verdadero.add(g);
            }
        }
        List<float[]> desconocidas = new ArrayList<>();
        for (int id : p.desconocidas) {
            for (int i : p.orden[id]) desconocidas.add(c.v[i]);
        }
        return comparar(prototipos, conocidas.toArray(new float[0][]),
                verdadero.stream().mapToInt(Integer::intValue).toArray(), desconocidas.toArray(new float[0][]));
    }

    /** Semilla independiente para cada repetición (mezcla de SplitMix64). */
    static long mezclar(long semilla, long i) {
        long z = semilla * 0x9E3779B97F4A7C15L + i;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    public static Resultado ejecutar(Conjunto c, Parametros p) throws InterruptedException {
        if (p.k < 3 || p.k > 10) throw new IllegalArgumentException("k debe estar entre 3 y 10: " + p.k);
        if (p.repeticiones < 1) throw new IllegalArgumentException("hace falta al menos una repetición");
        if (p.taus.length < 1) throw new IllegalArgumentException("hace falta al menos un umbral");
        int desconocidos = p.desconocidos >= 0 ? p.desconocidos : Math.max(1, c.identidades() / 4);
        if (desconocidos < 1) throw new IllegalArgumentException("hace falta al menos una identidad desconocida");
        int elegibles = c.conAlMenos(p.k + 1);
        int noElegibles = c.identidades() - elegibles;
        int maxN = elegibles - Math.max(0, desconocidos - noElegibles);

        List<Integer> caben = new ArrayList<>();
        List<Integer> omitidos = new ArrayList<>();
        for (int n : p.n) {
            if (n >= 1 && n <= maxN) caben.add(n);
            else omitidos.add(n);
        }
        if (caben.isEmpty()) {
            throw new IllegalArgumentException("ningún n cabe en los datos: " + c.identidades() + " identidades, "
                    + elegibles + " con más de k = " + p.k + " fotos, " + desconocidos
                    + " desconocidas; n máximo = " + Math.max(0, maxN));
        }
        Resultado r = new Resultado(caben.stream().mapToInt(Integer::intValue).toArray(),
                omitidos.stream().mapToInt(Integer::intValue).toArray(), p.taus.clone(), desconocidos, p.repeticiones);

        AtomicInteger numero = new AtomicInteger();
        ExecutorService calculo = Executors.newFixedThreadPool(Math.max(1, p.hilos),
                t -> new Thread(t, "calculo-" + numero.incrementAndGet()));
        try {
            List<Future<?>> tareas = new ArrayList<>();
            for (int rep = 0; rep < p.repeticiones; rep++) {
                Particion parte = particionar(c, p.k, desconocidos, mezclar(p.semilla, rep));
                for (int iN = 0; iN < r.n.length; iN++) {
                    int repeticion = rep;
                    int fila = iN;
                    tareas.add(calculo.submit(() -> {
                        Comparacion comp = comparar(c, parte, p.k, r.n[fila]);
                        double[][] porTau = new double[r.taus.length][];
                        for (int t = 0; t < r.taus.length; t++) porTau[t] = comp.metricas(r.taus[t]);
                        r.valor[fila][repeticion] = porTau;
                        r.sondasConocidas[fila][repeticion] = comp.conocida.length;
                        r.sondasDesconocidas[fila][repeticion] = comp.desconocida.length;
                    }));
                }
            }
            for (Future<?> f : tareas) {
                try {
                    f.get();
                } catch (ExecutionException e) {
                    throw new IllegalStateException("fallo en el cálculo", e.getCause());
                }
            }
        } finally {
            calculo.shutdownNow();
        }
        return r;
    }
}
