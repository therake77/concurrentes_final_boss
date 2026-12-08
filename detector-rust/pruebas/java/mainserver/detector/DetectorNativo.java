package mainserver.detector;

/**
 * Copia de la firma de {@code interfaces.md} §6.2, solo para probar la biblioteca. La clase de producción vive en
 * {@code mainserver-java}.
 */
final class DetectorNativo {
  private DetectorNativo() {}

  static native long crear(byte[] pesos); // 0 si los pesos no son válidos

  static native void destruir(long h);

  static native int detectar(
      long h,
      byte[] gris,
      int ancho,
      int alto,
      float umbral,
      int[] cajas, // 4 × max: x, y, ancho, alto
      float[] puntuaciones, // max
      byte[] recortes); // max × 4096
}
