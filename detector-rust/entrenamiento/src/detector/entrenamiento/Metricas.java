package detector.entrenamiento;

import java.util.Arrays;

/** Métricas de clasificación de recortes: precisión y recall por umbral, AUC, pérdida y temperatura. */
public final class Metricas {
  public static final float[] UMBRALES = {0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 0.95f, 0.98f, 0.99f};

  private Metricas() {
  }

  /** Probabilidad de cara a partir de la diferencia de logits l1 − l0, como en el detector (f32). */
  public static float probabilidad(double diferencia) {
    return (float) (1.0 / (1.0 + Math.exp(-diferencia)));
  }

  /** Entropía cruzada media de las diferencias de logits divididas por la temperatura. */
  public static double perdida(double[] diferencias, int[] etiquetas, double temperatura) {
    double suma = 0;
    for (int i = 0; i < diferencias.length; i++) {
      double z = diferencias[i] / temperatura;
      if (etiquetas[i] == 0) {
        z = -z;
      }
      // log(1 + e^−z) sin desbordar
      suma += z > 0 ? Math.log1p(Math.exp(-z)) : -z + Math.log1p(Math.exp(z));
    }
    return suma / Math.max(1, diferencias.length);
  }

  /** Área bajo la curva ROC (Mann-Whitney con empates a medias). */
  public static double auc(double[] diferencias, int[] etiquetas) {
    int n = diferencias.length;
    double[] positivos = new double[n];
    double[] negativos = new double[n];
    int np = 0;
    int nn = 0;
    for (int i = 0; i < n; i++) {
      if (etiquetas[i] == 1) {
        positivos[np++] = diferencias[i];
      } else {
        negativos[nn++] = diferencias[i];
      }
    }
    if (np == 0 || nn == 0) {
      return Double.NaN;
    }
    positivos = Arrays.copyOf(positivos, np);
    negativos = Arrays.copyOf(negativos, nn);
    Arrays.sort(positivos);
    Arrays.sort(negativos);
    double suma = 0;
    int menores = 0;
    int hasta = 0;
    for (double p : positivos) {
      while (menores < nn && negativos[menores] < p) {
        menores++;
      }
      hasta = Math.max(hasta, menores);
      while (hasta < nn && negativos[hasta] <= p) {
        hasta++;
      }
      suma += menores + 0.5 * (hasta - menores);
    }
    return suma / ((double) np * nn);
  }

  /** {precisión, recall, tasa de falsos positivos, exactitud} con puntuación ≥ umbral. */
  public static double[] enUmbral(double[] diferencias, int[] etiquetas, float umbral) {
    int vp = 0;
    int fp = 0;
    int fn = 0;
    int vn = 0;
    for (int i = 0; i < diferencias.length; i++) {
      boolean cara = probabilidad(diferencias[i]) >= umbral;
      if (etiquetas[i] == 1) {
        vp += cara ? 1 : 0;
        fn += cara ? 0 : 1;
      } else {
        fp += cara ? 1 : 0;
        vn += cara ? 0 : 1;
      }
    }
    return new double[] {vp / (double) Math.max(1, vp + fp), vp / (double) Math.max(1, vp + fn),
        fp / (double) Math.max(1, fp + vn), (vp + vn) / (double) Math.max(1, diferencias.length)};
  }

  public static String tabla(double[] diferencias, int[] etiquetas) {
    StringBuilder s = new StringBuilder("  umbral  precisión  recall   tasa FP  exactitud\n");
    for (float u : UMBRALES) {
      double[] m = enUmbral(diferencias, etiquetas, u);
      s.append(String.format("  %.2f    %.4f     %.4f   %.5f  %.4f%n", u, m[0], m[1], m[2], m[3]));
    }
    return s.toString();
  }

  /**
   * Temperatura que minimiza la pérdida de validación (búsqueda de la sección áurea en [0,25, 8]). Dividir los
   * logits por ella no cambia qué se clasifica como cara con umbral 0,5 ni el orden de las puntuaciones.
   */
  public static double temperatura(double[] diferencias, int[] etiquetas) {
    double a = Math.log(0.25);
    double b = Math.log(8);
    double r = (Math.sqrt(5) - 1) / 2;
    for (int i = 0; i < 60; i++) {
      double c = b - r * (b - a);
      double d = a + r * (b - a);
      if (perdida(diferencias, etiquetas, Math.exp(c)) < perdida(diferencias, etiquetas, Math.exp(d))) {
        b = d;
      } else {
        a = c;
      }
    }
    return Math.exp((a + b) / 2);
  }

  /** Fracción de muestras con puntuación 1,0 exacta en f32 (empatan en el NMS). */
  public static double saturadas(double[] diferencias) {
    int s = 0;
    for (double d : diferencias) {
      s += probabilidad(d) == 1.0f ? 1 : 0;
    }
    return s / (double) Math.max(1, diferencias.length);
  }
}
