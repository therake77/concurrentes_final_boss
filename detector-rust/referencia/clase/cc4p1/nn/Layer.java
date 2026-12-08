package cc4p1.nn;

import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Capa del framework. Todas las capas son de una sola muestra (imagen o vector
 * fila) y comparten el mismo contrato de forward/backward.
 *
 * <p>El entrenamiento se hace por mini-lotes acumulando gradientes: cada capa
 * con parametros mantiene un acumulador de gradientes al que {@link #accumulateGrad()}
 * suma el gradiente de la muestra recien procesada y que {@link #zeroGrad()}
 * reinicia al comenzar el lote. {@link #replica(MatOps)} devuelve una capa con
 * los mismos parametros (compartidos, solo lectura) y caches propias, para poder
 * procesar muestras en paralelo sin condiciones de carrera.
 */
public interface Layer {
  int TYPE_LINEAR = 0;
  int TYPE_CONV = 1;
  int TYPE_FLATTEN = 2;
  int TYPE_MAXPOOL = 3;

  void init(int seed);

  Matriz forward(Matriz input) throws IllegalArgumentException;

  Matriz backward(Matriz gradOutput) throws IllegalArgumentException;

  void writeTo(DataOutputStream out) throws IOException;

  /** Replica con los mismos parametros compartidos y caches independientes. */
  Layer replica(MatOps ops);

  /** true si la capa tiene pesos y sesgos entrenables. */
  default boolean hasParams() {
    return false;
  }

  /** Pesos actuales (referencia), o null si no tiene. */
  default Matriz paramWeights() {
    return null;
  }

  /** Sesgos actuales (referencia), o null si no tiene. */
  default Matriz paramBias() {
    return null;
  }

  /** Acumulador de gradientes de los pesos, o null si no tiene. */
  default Matriz gradWeights() {
    return null;
  }

  /** Acumulador de gradientes de los sesgos, o null si no tiene. */
  default Matriz gradBias() {
    return null;
  }

  /** Reinicia el acumulador de gradientes (inicio de un mini-lote). */
  default void zeroGrad() {
  }

  /** Suma al acumulador el gradiente de la ultima muestra procesada. */
  default void accumulateGrad() {
  }
}
