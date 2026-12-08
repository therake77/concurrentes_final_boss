package cc4p1.train;

import cc4p1.nn.Matriz;

/**
 * Perdida de entropia cruzada con softmax fusionada, numericamente estable
 * (resta el maximo antes de exponenciar).
 */
public final class SoftmaxCrossEntropy {
  private SoftmaxCrossEntropy() {
  }

  public static double[] softmax(double[] z) {
    double max = z[0];
    for (int i = 1; i < z.length; i++) {
      if (z[i] > max) {
        max = z[i];
      }
    }
    double[] out = new double[z.length];
    double sum = 0.0;
    for (int i = 0; i < z.length; i++) {
      out[i] = Math.exp(z[i] - max);
      sum += out[i];
    }
    for (int i = 0; i < z.length; i++) {
      out[i] /= sum;
    }
    return out;
  }

  /** Perdida para un vector de logits (1 x n) y su clase objetivo. */
  public static double loss(Matriz logits, int target) {
    double[] p = softmax(logits.data);
    return -Math.log(Math.max(p[target], 1e-12));
  }

  /** Gradiente dL/dlogits = softmax(logits) - onehot(target). */
  public static Matriz grad(Matriz logits, int target) {
    double[] p = softmax(logits.data);
    Matriz g = new Matriz(logits.n_rows, logits.n_cols);
    System.arraycopy(p, 0, g.data, 0, p.length);
    g.data[target] -= 1.0;
    return g;
  }

  /** Indice del mayor logit. */
  public static int argmax(Matriz logits) {
    int best = 0;
    double bestVal = logits.data[0];
    for (int i = 1; i < logits.data.length; i++) {
      if (logits.data[i] > bestVal) {
        bestVal = logits.data[i];
        best = i;
      }
    }
    return best;
  }
}
