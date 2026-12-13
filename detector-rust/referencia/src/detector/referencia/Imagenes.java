package detector.referencia;

/** Reducción bilineal (ALGORITMO.md §3) y recortes (§6 y §10). */
public final class Imagenes {
  public static final int LADO_RECORTE = 64;

  private Imagenes() {
  }

  /**
   * Reduce {@code src} a {@code rw × rh} con centros de píxel, sin antialias y sin redondear.
   *
   * @return valores en [0, 255] en coma flotante, por filas
   */
  public static double[] reducir(Gris src, int rw, int rh) {
    int w = src.ancho;
    int h = src.alto;
    int[] x0 = new int[rw];
    int[] x1 = new int[rw];
    double[] fx = new double[rw];
    double razonX = w / (double) rw;
    for (int x = 0; x < rw; x++) {
      double s = (x + 0.5) * razonX - 0.5;
      s = Math.max(0.0, Math.min(w - 1, s));
      x0[x] = (int) Math.floor(s);
      x1[x] = Math.min(x0[x] + 1, w - 1);
      fx[x] = s - x0[x];
    }
    double razonY = h / (double) rh;
    double[] r = new double[rw * rh];
    for (int y = 0; y < rh; y++) {
      double s = (y + 0.5) * razonY - 0.5;
      s = Math.max(0.0, Math.min(h - 1, s));
      int y0 = (int) Math.floor(s);
      int y1 = Math.min(y0 + 1, h - 1);
      double fy = s - y0;
      int f0 = y0 * w;
      int f1 = y1 * w;
      for (int x = 0; x < rw; x++) {
        double arriba = (1 - fx[x]) * (src.pixeles[f0 + x0[x]] & 0xFF) + fx[x] * (src.pixeles[f0 + x1[x]] & 0xFF);
        double abajo = (1 - fx[x]) * (src.pixeles[f1 + x0[x]] & 0xFF) + fx[x] * (src.pixeles[f1 + x1[x]] & 0xFF);
        r[y * rw + x] = (1 - fy) * arriba + fy * abajo;
      }
    }
    return r;
  }

  /** floor(v + 0,5) recortado a [0, 255]. */
  public static byte redondear(double v) {
    return (byte) Math.max(0, Math.min(255, (int) Math.floor(v + 0.5)));
  }

  /** Cuadrado L×L con esquina (ox, oy), replicando los bordes del frame. */
  public static Gris cuadrado(Gris frame, int ox, int oy, int lado) {
    Gris q = new Gris(lado, lado);
    for (int v = 0; v < lado; v++) {
      int y = Math.max(0, Math.min(frame.alto - 1, oy + v));
      for (int u = 0; u < lado; u++) {
        int x = Math.max(0, Math.min(frame.ancho - 1, ox + u));
        q.pixeles[v * lado + u] = frame.pixeles[y * frame.ancho + x];
      }
    }
    return q;
  }

  /** Cuadrado {@code (ox, oy, lado)} del frame reducido a {@code destino × destino} en u8. */
  public static byte[] cuadradoReducido(Gris frame, int ox, int oy, int lado, int destino) {
    double[] v = reducir(cuadrado(frame, ox, oy, lado), destino, destino);
    byte[] r = new byte[v.length];
    for (int i = 0; i < v.length; i++) {
      r[i] = redondear(v[i]);
    }
    return r;
  }

  /** Lado del recorte de una caja: floor(1,2 · max(ancho, alto) + 0,5). */
  public static int ladoRecorte(int ancho, int alto) {
    return (int) Math.floor(1.2 * Math.max(ancho, alto) + 0.5);
  }

  /**
   * Recorte centrado de 1,2 veces la caja reducido a {@code destino × destino} (§6). Con destino 64 es el
   * recorte del detector; con 24 y la caja anotada, un positivo de entrenamiento (§10).
   */
  public static byte[] recorte(Gris frame, int x, int y, int ancho, int alto, int destino) {
    int lado = ladoRecorte(ancho, alto);
    int ox = Math.floorDiv(2 * x + ancho - lado, 2);
    int oy = Math.floorDiv(2 * y + alto - lado, 2);
    return cuadradoReducido(frame, ox, oy, lado, destino);
  }
}
