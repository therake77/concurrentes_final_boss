package detector.referencia;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;

/**
 * Detector de referencia (interfaces.md §6.3, ALGORITMO.md §2 a §7), en {@code double} y de un solo hilo.
 * La biblioteca Rust debe dar las mismas cajas con la tolerancia de ALGORITMO.md §8.
 *
 * <p>Sin estado mutable: la misma instancia se puede usar desde varios hilos a la vez.
 */
public final class DetectorReferencia {
  /** Una escala: tamaño del frame reducido. */
  public static final class Escala {
    public final int rw;
    public final int rh;

    Escala(int rw, int rh) {
      this.rw = rw;
      this.rh = rh;
    }
  }

  /** Puntuaciones (softmax de la clase cara) de todas las celdas de una escala. */
  public static final class MapaPuntuaciones {
    public final Escala escala;
    public final int alto;
    public final int ancho;
    public final float[] p;

    MapaPuntuaciones(Escala escala, int alto, int ancho, float[] p) {
      this.escala = escala;
      this.alto = alto;
      this.ancho = ancho;
      this.p = p;
    }
  }

  public final ModeloDetector modelo;

  public DetectorReferencia(ModeloDetector modelo) {
    this.modelo = modelo;
  }

  public static DetectorReferencia cargar(byte[] pesos) {
    return new DetectorReferencia(ModeloDetector.cargar(pesos));
  }

  /** Escalas a procesar para un frame de {@code ancho × alto} (§2). */
  public List<Escala> escalas(int ancho, int alto) {
    List<Escala> r = new ArrayList<>();
    double cara = modelo.caraMinPx;
    double factor = modelo.factorEscala;
    while (cara <= Math.min(ancho, alto)) {
      double f = modelo.ventanaAncho / cara;
      int rw = (int) Math.floor(ancho * f + 0.5);
      int rh = (int) Math.floor(alto * f + 0.5);
      if (rw >= modelo.ventanaAncho && rh >= modelo.ventanaAlto) {
        r.add(new Escala(rw, rh));
      }
      cara = cara * factor;
    }
    return r;
  }

  /** Mapa de puntuaciones de una escala (§3 y §4). */
  public MapaPuntuaciones puntuar(Gris frame, Escala e) {
    double[] entrada = Imagenes.reducir(frame, e.rw, e.rh);
    for (int k = 0; k < entrada.length; k++) {
      entrada[k] = entrada[k] / 255.0;
    }
    ModeloDetector.Mapa m = modelo.evaluar(entrada, e.rh, e.rw);
    int n = m.alto * m.ancho;
    float[] p = new float[n];
    for (int k = 0; k < n; k++) {
      p[k] = (float) (1.0 / (1.0 + Math.exp(m.v[k] - m.v[n + k])));
    }
    return new MapaPuntuaciones(e, m.alto, m.ancho, p);
  }

  /** Añade a {@code salida} las candidatas de un mapa, en orden de fila y columna. */
  public void candidatasDe(Gris frame, MapaPuntuaciones m, float umbral, List<Caja> salida) {
    int w = frame.ancho;
    int h = frame.alto;
    double razonX = w / (double) m.escala.rw;
    double razonY = h / (double) m.escala.rh;
    int s = modelo.pasoTotal;
    int anchoVentana = (int) Math.floor(modelo.ventanaAncho * razonX + 0.5);
    int altoVentana = (int) Math.floor(modelo.ventanaAlto * razonY + 0.5);
    for (int i = 0; i < m.alto; i++) {
      for (int j = 0; j < m.ancho; j++) {
        float p = m.p[i * m.ancho + j];
        if (p >= umbral) {
          int x = (int) Math.floor((double) j * s * razonX + 0.5);
          int y = (int) Math.floor((double) i * s * razonY + 0.5);
          int ancho = Math.min(x + anchoVentana, w) - x;
          int alto = Math.min(y + altoVentana, h) - y;
          // Solo posible con modelos raros (paso total mayor que la ventana): la caja cae fuera.
          if (ancho > 0 && alto > 0) {
            salida.add(new Caja(x, y, ancho, alto, p, m.escala.rw, m.escala.rh, i, j));
          }
        }
      }
    }
  }

  /** Todas las candidatas en orden de generación: escala, fila, columna. */
  public List<Caja> candidatas(Gris frame, float umbral) {
    List<Caja> r = new ArrayList<>();
    for (Escala e : escalas(frame.ancho, frame.alto)) {
      candidatasDe(frame, puntuar(frame, e), umbral, r);
    }
    return r;
  }

  /**
   * NMS voraz (§5). No modifica la lista de entrada.
   *
   * @param observador si no es null, recibe cada IoU que se compara contra {@code nmsIoU}
   */
  public static List<Caja> nms(List<Caja> candidatas, double nmsIoU, int maximo, DoubleConsumer observador) {
    List<Caja> orden = new ArrayList<>(candidatas);
    orden.sort((a, b) -> Float.compare(b.puntuacion, a.puntuacion)); // ordenación estable
    boolean[] fuera = new boolean[orden.size()];
    List<Caja> r = new ArrayList<>();
    for (int a = 0; a < orden.size() && r.size() < maximo; a++) {
      if (fuera[a]) {
        continue;
      }
      Caja elegida = orden.get(a);
      r.add(elegida);
      for (int b = a + 1; b < orden.size(); b++) {
        if (!fuera[b]) {
          double iou = Caja.iou(elegida, orden.get(b));
          if (observador != null) {
            observador.accept(iou);
          }
          if (iou > nmsIoU) {
            fuera[b] = true;
          }
        }
      }
    }
    return r;
  }

  /**
   * Detección completa. Valida los argumentos como {@code det_detectar} (§7).
   *
   * @return hasta {@code maxCajas} cajas, por puntuación descendente
   */
  public List<Caja> detectar(Gris frame, float umbral, int maxCajas) {
    if (frame == null || maxCajas < 0 || Float.isNaN(umbral)
        || Math.max(frame.ancho, frame.alto) > 1920 || Math.min(frame.ancho, frame.alto) > 1080) {
      throw new IllegalArgumentException("argumentos inválidos");
    }
    return nms(candidatas(frame, umbral), modelo.nmsIoU, maxCajas, null);
  }

  /** Recorte de 64×64 de una caja (§6). */
  public static byte[] recorte(Gris frame, Caja c) {
    return Imagenes.recorte(frame, c.x, c.y, c.ancho, c.alto, Imagenes.LADO_RECORTE);
  }

  /** La ventana exacta que vio la red para una caja, redondeada a u8 (para minería de negativos). */
  public byte[] ventanaVista(double[] frameReducido, Caja c) {
    int s = modelo.pasoTotal;
    int wv = modelo.ventanaAncho;
    int hv = modelo.ventanaAlto;
    byte[] r = new byte[wv * hv];
    for (int v = 0; v < hv; v++) {
      int y = Math.min(c.rh - 1, c.i * s + v);
      for (int u = 0; u < wv; u++) {
        int x = Math.min(c.rw - 1, c.j * s + u);
        r[v * wv + u] = Imagenes.redondear(frameReducido[y * c.rw + x]);
      }
    }
    return r;
  }
}
