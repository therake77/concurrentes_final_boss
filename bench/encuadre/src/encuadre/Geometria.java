package encuadre;

/**
 * Cuentas de la medición, separadas para probarlas sin la biblioteca del detector.
 *
 * <p>Cuadrado del detector: {@code detector-rust/ALGORITMO.md} §6 (contrato en {@code interfaces.md} §6.3).
 * Cuadrado de CelebA: D-33 (lado 128, columnas 25 a 152 y filas 50 a 177 de la imagen alineada de 178×218).
 */
final class Geometria {
  private Geometria() {}

  /** Tamaño de las imágenes alineadas de CelebA. */
  static final int CELEBA_ANCHO = 178;

  static final int CELEBA_ALTO = 218;

  /** Recorte de D-33: esquina (25, 50), lado 128. */
  static final Cuadrado CELEBA = new Cuadrado(25, 50, 128);

  /** Cuadrado con esquina en {@code (x, y)} y lado {@code lado}, en píxeles del frame. */
  record Cuadrado(int x, int y, int lado) {
    double centroX() {
      return x + lado / 2.0;
    }

    double centroY() {
      return y + lado / 2.0;
    }
  }

  /**
   * Cuadrado que lee el detector para el recorte de 64×64: {@code L = floor(1,2·max(ancho, alto) + 0,5)},
   * {@code ox = floorDiv(2·x + ancho − L, 2)}, igual en y.
   */
  static Cuadrado cuadradoDetector(int x, int y, int ancho, int alto) {
    int lado = (int) Math.floor(1.2 * Math.max(ancho, alto) + 0.5);
    return new Cuadrado(Math.floorDiv(2 * x + ancho - lado, 2), Math.floorDiv(2 * y + alto - lado, 2), lado);
  }

  /** Superposición (IoU) de dos cuadrados. */
  static double iou(Cuadrado a, Cuadrado b) {
    long ix = Math.max(0, Math.min(a.x + a.lado, b.x + b.lado) - Math.max(a.x, b.x));
    long iy = Math.max(0, Math.min(a.y + a.lado, b.y + b.lado) - Math.max(a.y, b.y));
    long inter = ix * iy;
    long union = (long) a.lado * a.lado + (long) b.lado * b.lado - inter;
    return union == 0 ? 0 : (double) inter / union;
  }

  /**
   * Lee el cuadrado {@code c} del frame (bordes replicados) y lo reduce a {@code lado × lado} con la bilineal de
   * {@code ALGORITMO.md} §3, redondeando como §6. Se usa solo para el mosaico de muestras.
   */
  static byte[] recortar(byte[] gris, int ancho, int alto, Cuadrado c, int lado) {
    byte[] salida = new byte[lado * lado];
    double paso = (double) c.lado / lado;
    for (int v = 0; v < lado; v++) {
      double sy = Math.min(Math.max((v + 0.5) * paso - 0.5, 0), c.lado - 1);
      int y0 = (int) Math.floor(sy);
      int y1 = Math.min(y0 + 1, c.lado - 1);
      double fy = sy - y0;
      for (int u = 0; u < lado; u++) {
        double sx = Math.min(Math.max((u + 0.5) * paso - 0.5, 0), c.lado - 1);
        int x0 = (int) Math.floor(sx);
        int x1 = Math.min(x0 + 1, c.lado - 1);
        double fx = sx - x0;
        double p00 = pixel(gris, ancho, alto, c.x + x0, c.y + y0);
        double p01 = pixel(gris, ancho, alto, c.x + x1, c.y + y0);
        double p10 = pixel(gris, ancho, alto, c.x + x0, c.y + y1);
        double p11 = pixel(gris, ancho, alto, c.x + x1, c.y + y1);
        double val = (1 - fy) * ((1 - fx) * p00 + fx * p01) + fy * ((1 - fx) * p10 + fx * p11);
        salida[v * lado + u] = (byte) Math.min(255, Math.max(0, (int) Math.floor(val + 0.5)));
      }
    }
    return salida;
  }

  private static int pixel(byte[] gris, int ancho, int alto, int x, int y) {
    int cx = Math.min(Math.max(x, 0), ancho - 1);
    int cy = Math.min(Math.max(y, 0), alto - 1);
    return gris[cy * ancho + cx] & 0xFF;
  }

  /** Percentil {@code p} (0–1) de valores ya ordenados, con interpolación lineal. */
  static double percentil(double[] ordenados, double p) {
    if (ordenados.length == 0) {
      return Double.NaN;
    }
    double pos = p * (ordenados.length - 1);
    int i = (int) Math.floor(pos);
    int j = Math.min(i + 1, ordenados.length - 1);
    return ordenados[i] + (pos - i) * (ordenados[j] - ordenados[i]);
  }
}
