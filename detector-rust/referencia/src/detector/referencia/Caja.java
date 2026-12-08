package detector.referencia;

/**
 * Caja en píxeles del frame original, ya recortada a sus límites. Los campos de escala ({@code rw, rh, i, j})
 * dicen de qué celda salió: los usa la minería de falsos positivos.
 */
public final class Caja {
  public final int x;
  public final int y;
  public final int ancho;
  public final int alto;
  public final float puntuacion;
  public final int rw;
  public final int rh;
  public final int i;
  public final int j;

  public Caja(int x, int y, int ancho, int alto, float puntuacion, int rw, int rh, int i, int j) {
    this.x = x;
    this.y = y;
    this.ancho = ancho;
    this.alto = alto;
    this.puntuacion = puntuacion;
    this.rw = rw;
    this.rh = rh;
    this.i = i;
    this.j = j;
  }

  public Caja(int x, int y, int ancho, int alto) {
    this(x, y, ancho, alto, 0f, 0, 0, 0, 0);
  }

  /** Intersección sobre unión en double. */
  public static double iou(Caja a, Caja b) {
    long iw = Math.max(0, Math.min(a.x + a.ancho, b.x + b.ancho) - Math.max(a.x, b.x));
    long ih = Math.max(0, Math.min(a.y + a.alto, b.y + b.alto) - Math.max(a.y, b.y));
    long inter = iw * ih;
    long union = (long) a.ancho * a.alto + (long) b.ancho * b.alto - inter;
    return union > 0 ? inter / (double) union : 0.0;
  }

  @Override
  public String toString() {
    return "[" + x + ", " + y + ", " + ancho + "x" + alto + ", p=" + puntuacion + "]";
  }
}
