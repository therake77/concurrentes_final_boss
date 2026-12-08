package cc4p1.train;

import cc4p1.nn.Matriz;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Descenso de gradiente estocastico con momento y decaimiento de pesos (weight
 * decay). Mantiene una velocidad por parametro identificada por la matriz
 * (identidad, no {@code equals}).
 */
public class SGD implements Optimizer {
  private final double momentum;
  private final double weightDecay;
  private final Map<Matriz, double[]> velocity = new IdentityHashMap<>();

  public SGD(double momentum, double weightDecay) {
    this.momentum = momentum;
    this.weightDecay = weightDecay;
  }

  /** Velocidad de un parametro (agregado a la copia: la guardan y restauran los checkpoints). */
  public double[] velocidad(Matriz param) {
    double[] v = this.velocity.get(param);
    if (v == null) {
      v = new double[param.data.length];
      this.velocity.put(param, v);
    }
    return v;
  }

  public void step(Matriz param, Matriz grad, double lr) {
    double[] v = velocidad(param);
    for (int i = 0; i < param.data.length; i++) {
      double g = grad.data[i] + this.weightDecay * param.data[i];
      v[i] = this.momentum * v[i] - lr * g;
      param.data[i] += v[i];
    }
  }
}
