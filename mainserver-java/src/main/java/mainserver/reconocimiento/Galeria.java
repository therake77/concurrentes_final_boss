package mainserver.reconocimiento;

import java.util.List;

/**
 * Copia inmutable de la galería vigente (D-10): un prototipo por persona y la versión de embeddings con que se
 * calcularon. La arma quien lee la máquina de estados; el pipeline la usa sin candados.
 *
 * <p>Reconocer = similitud coseno contra todos los prototipos; la mejor sobre el umbral gana; si no, desconocido
 * ({@code personaId 0}).
 */
public final class Galeria {
  /** Una persona de la galería. */
  public record Persona(int id, String nombre, float[] prototipo) {}

  /** Resultado de comparar un embedding: {@code personaId} 0 si es desconocido; la similitud es la mejor. */
  public record Coincidencia(int personaId, String nombre, float similitud) {}

  public static final Galeria VACIA = new Galeria(0, null, List.of());

  private final int version;
  private final byte[] sha;
  private final List<Persona> personas;

  public Galeria(int version, byte[] sha, List<Persona> personas) {
    this.version = version;
    this.sha = sha;
    this.personas = List.copyOf(personas);
  }

  /** Versión de embeddings (0 si no hay modelo activo). */
  public int version() {
    return version;
  }

  /** SHA-256 del modelo de embeddings de esa versión ({@code null} con versión 0). */
  public byte[] sha() {
    return sha;
  }

  public List<Persona> personas() {
    return personas;
  }

  public Coincidencia comparar(float[] v, float umbral) {
    Persona mejor = null;
    double mejorSim = -1;
    for (Persona p : personas) {
      double s = coseno(v, p.prototipo());
      if (s > mejorSim) {
        mejorSim = s;
        mejor = p;
      }
    }
    float sim = (float) Math.max(-1, Math.min(1, mejorSim));
    if (mejor == null) {
      return new Coincidencia(0, null, 0f);
    }
    return mejorSim >= umbral ? new Coincidencia(mejor.id(), mejor.nombre(), sim) : new Coincidencia(0, null, sim);
  }

  static double coseno(float[] a, float[] b) {
    double ab = 0, aa = 0, bb = 0;
    for (int i = 0; i < a.length && i < b.length; i++) {
      ab += (double) a[i] * b[i];
      aa += (double) a[i] * a[i];
      bb += (double) b[i] * b[i];
    }
    return aa == 0 || bb == 0 || Double.isNaN(ab) ? -1 : ab / Math.sqrt(aa * bb);
  }

  /** Prototipo: promedio de los embeddings, normalizado a longitud 1 (D-10). */
  public static float[] prototipo(List<float[]> vectores) {
    if (vectores.isEmpty()) {
      throw new IllegalArgumentException("sin vectores");
    }
    int d = vectores.get(0).length;
    double[] suma = new double[d];
    for (float[] v : vectores) {
      for (int i = 0; i < d; i++) {
        suma[i] += v[i];
      }
    }
    double norma = 0;
    for (double x : suma) {
      norma += x * x;
    }
    norma = Math.sqrt(norma);
    if (norma == 0 || Double.isNaN(norma)) {
      throw new IllegalArgumentException("prototipo nulo");
    }
    float[] p = new float[d];
    for (int i = 0; i < d; i++) {
      p[i] = (float) (suma[i] / norma);
    }
    return p;
  }
}
