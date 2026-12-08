package cc4p1.train;

import cc4p1.nn.Matriz;

/** Actualizacion de parametros a partir de un gradiente. */
public interface Optimizer {
  /**
   * Aplica un paso sobre {@code param} usando {@code grad}. Ambas matrices
   * tienen la misma forma.
   */
  void step(Matriz param, Matriz grad, double lr);
}
