package mainserver.detector;

/**
 * Una caja del detector en píxeles del frame original (interfaces.md §6.3), su puntuación (probabilidad de cara)
 * y el recorte de 64×64 en gris, por filas, que se envía en {@code EMBED}.
 */
public record Deteccion(int x, int y, int ancho, int alto, float puntuacion, byte[] recorte) {
  /** Lado del recorte (§6.3). */
  public static final int LADO_RECORTE = 64;

  /** Bytes de un recorte: 64 × 64. */
  public static final int BYTES_RECORTE = LADO_RECORTE * LADO_RECORTE;

  public Deteccion {
    if (recorte == null || recorte.length != BYTES_RECORTE) {
      throw new IllegalArgumentException("el recorte debe tener " + BYTES_RECORTE + " bytes");
    }
  }
}
