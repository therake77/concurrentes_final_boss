package exactitudn;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Embeddings agrupados por identidad. Inmutable: los hilos de cálculo lo leen sin candados. */
public final class Conjunto {
    /** Un embedding por foto. */
    public final float[][] v;
    /** {@code fotos[i]}: posiciones en {@link #v} de las fotos de la identidad i. */
    final int[][] fotos;

    private Conjunto(float[][] v, int[][] fotos) {
        this.v = v;
        this.fotos = fotos;
    }

    public static Conjunto de(int[] etiquetas, float[][] v) {
        if (etiquetas.length != v.length) throw new IllegalArgumentException("etiquetas y vectores no coinciden");
        Map<Integer, List<Integer>> grupos = new TreeMap<>();
        for (int i = 0; i < etiquetas.length; i++) {
            grupos.computeIfAbsent(etiquetas[i], e -> new ArrayList<>()).add(i);
        }
        int[][] fotos = new int[grupos.size()][];
        int i = 0;
        for (List<Integer> g : grupos.values()) fotos[i++] = g.stream().mapToInt(Integer::intValue).toArray();
        return new Conjunto(v, fotos);
    }

    public int identidades() {
        return fotos.length;
    }

    public int totalFotos() {
        return v.length;
    }

    /** Cuántas identidades tienen al menos {@code min} fotos. */
    public int conAlMenos(int min) {
        int n = 0;
        for (int[] f : fotos) if (f.length >= min) n++;
        return n;
    }

    /** Similitud coseno de dos embeddings de longitud 1: su producto punto. */
    public static double similitud(float[] a, float[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) s += (double) a[i] * b[i];
        return s;
    }

    /** Prototipo (D-10): promedio de los vectores indicados, normalizado a longitud 1. */
    public static float[] prototipo(float[][] v, int[] indices) {
        double[] suma = new double[v[indices[0]].length];
        for (int i : indices) {
            for (int j = 0; j < suma.length; j++) suma[j] += v[i][j];
        }
        double norma = 0;
        for (double x : suma) norma += x * x;
        norma = Math.sqrt(norma);
        float[] p = new float[suma.length];
        // Promediar y normalizar da lo mismo que normalizar la suma.
        if (norma > 0) {
            for (int j = 0; j < p.length; j++) p[j] = (float) (suma[j] / norma);
        }
        return p;
    }
}
