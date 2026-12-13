package mainserver.camaras;

import java.util.function.IntPredicate;

/**
 * Asignación de cámaras (D-12, arquitectura.md §5): {@code dueño(c)} = la primera instancia viva en la secuencia
 * {@code c mod N, (c+1) mod N, …}, con N = instancias configuradas y las vivas según el log.
 *
 * <p>Los ids de instancia van de 1 a N, así que el resto 0 corresponde a la instancia N: la cámara 1 es de la
 * instancia 1, la 4 de la 4 y la 5 otra vez de la 1 (con N = 4).
 *
 * <p>Determinista y sin estado: cada instancia la calcula sobre su máquina de estados y todas llegan a lo mismo.
 */
public final class Asignacion {
  private Asignacion() {}

  /** Instancia dueña de la cámara {@code camara} (≥ 1), o 0 si no hay ninguna viva. */
  public static int dueno(int camara, int n, IntPredicate viva) {
    if (camara < 1 || n < 1) {
      throw new IllegalArgumentException("cámara " + camara + ", N " + n);
    }
    for (int k = 0; k < n; k++) {
      int resto = (int) ((camara + (long) k) % n);
      int id = resto == 0 ? n : resto;
      if (viva.test(id)) {
        return id;
      }
    }
    return 0;
  }
}
