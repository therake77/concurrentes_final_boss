package detector.referencia;

import java.util.ArrayList;
import java.util.List;

/**
 * Modelo de detector validado (ALGORITMO.md §1) y convertido a totalmente convolucional
 * (interfaces.md §7.2). Toda la aritmética es en {@code double}.
 *
 * <p>Inmutable: se puede compartir entre hilos sin candados; cada llamada a {@link #evaluar} usa sus
 * propios arreglos.
 */
public final class ModeloDetector {
  public final int ventanaAlto;
  public final int ventanaAncho;
  public final float caraMinPx;
  public final float factorEscala;
  public final float nmsIoU;
  /** Paso total S: producto de los pasos de CONV y MAXPOOL de las capas evaluadas. */
  public final int pasoTotal;

  /** Operación sobre un mapa: convolución (incluye las densas convertidas) o max pooling. */
  private static final class Op {
    boolean pool;
    int entradas; // canales de entrada
    int salidas; // canales de salida
    int kh;
    int kw;
    int paso;
    int relleno;
    int activacion;
    double[] w; // [salidas][entradas][kh][kw]
    double[] b;
  }

  private final List<Op> ops;

  /** Mapa de canales×alto×ancho. */
  public static final class Mapa {
    public final int canales;
    public final int alto;
    public final int ancho;
    public final double[] v;

    public Mapa(int canales, int alto, int ancho, double[] v) {
      this.canales = canales;
      this.alto = alto;
      this.ancho = ancho;
      this.v = v;
    }
  }

  private ModeloDetector(Cubw m, List<Op> ops, int pasoTotal) {
    this.ventanaAlto = m.alto;
    this.ventanaAncho = m.ancho;
    this.caraMinPx = m.caraMinPx;
    this.factorEscala = m.factorEscala;
    this.nmsIoU = m.nmsIoU;
    this.ops = ops;
    this.pasoTotal = pasoTotal;
  }

  public static ModeloDetector cargar(byte[] pesos) {
    return desde(Cubw.leer(pesos));
  }

  public static ModeloDetector desde(Cubw m) {
    exigir(m.tipoModelo == 1, "tipoModelo debe ser 1");
    exigir(m.canales == 1, "canales debe ser 1");
    exigir(m.alto >= 8 && m.alto <= 128 && m.ancho >= 8 && m.ancho <= 128, "ventana fuera de [8, 128]");
    exigir(m.normalizacion == 0, "normalización debe ser 0");
    exigir(m.salidaNormalizada == 0, "salidaNormalizada debe ser 0");
    exigir(Float.isFinite(m.caraMinPx) && m.caraMinPx >= 8f && m.caraMinPx <= 1920f, "caraMínPx fuera de rango");
    // Comparación en float: 1,05f ampliado a double queda por debajo de 1.05.
    exigir(Float.isFinite(m.factorEscala) && m.factorEscala >= 1.05f && m.factorEscala <= 4f,
        "factorEscala fuera de rango");
    exigir(Float.isFinite(m.nmsIoU) && m.nmsIoU >= 0f && m.nmsIoU <= 1f, "nmsIoU fuera de rango");
    exigir(m.capaSalida >= 0 && m.capaSalida < m.capas.size(), "capaSalida fuera de rango");

    // Forma que sale de cada capa para una ventana: (c, h, w) mientras es mapa; n si ya se aplanó.
    int c = 1;
    int h = m.alto;
    int w = m.ancho;
    boolean plano = false;
    int n = 0;
    // Forma del mapa que se aplanó (la usa la primera densa como tamaño de su filtro).
    int fc = 0;
    int fh = 0;
    int fw = 0;
    boolean primeraDensa = false;
    long paso = 1;
    List<Op> ops = new ArrayList<>();

    for (int i = 0; i < m.capas.size(); i++) {
      Cubw.Capa capa = m.capas.get(i);
      boolean evaluada = i <= m.capaSalida;
      if (capa.pesos != null) {
        finitos(capa.pesos);
        finitos(capa.sesgos);
      }
      switch (capa.tipo) {
        case Cubw.CONV: {
          exigir(!plano, "CONV después de FLATTEN");
          exigir(capa.canales == c && capa.alto == h && capa.ancho == w, "forma de CONV incoherente");
          exigir(capa.relleno < capa.k, "relleno de CONV mayor o igual que el kernel");
          exigir((long) h + 2L * capa.relleno >= capa.k && (long) w + 2L * capa.relleno >= capa.k,
              "kernel de CONV mayor que su entrada");
          h = (h + 2 * capa.relleno - capa.k) / capa.paso + 1;
          w = (w + 2 * capa.relleno - capa.k) / capa.paso + 1;
          if (evaluada) {
            Op op = new Op();
            op.entradas = c;
            op.salidas = capa.salidas;
            op.kh = capa.k;
            op.kw = capa.k;
            op.paso = capa.paso;
            op.relleno = capa.relleno;
            op.activacion = capa.activacion;
            op.w = ampliar(capa.pesos);
            op.b = ampliar(capa.sesgos);
            ops.add(op);
            paso *= capa.paso;
          }
          c = capa.salidas;
          break;
        }
        case Cubw.MAXPOOL: {
          exigir(!plano, "MAXPOOL después de FLATTEN");
          exigir(capa.canales == c && capa.alto == h && capa.ancho == w, "forma de MAXPOOL incoherente");
          exigir(h >= capa.k && w >= capa.k, "ventana de MAXPOOL mayor que su entrada");
          h = (h - capa.k) / capa.paso + 1;
          w = (w - capa.k) / capa.paso + 1;
          if (evaluada) {
            Op op = new Op();
            op.pool = true;
            op.entradas = c;
            op.salidas = c;
            op.kh = capa.k;
            op.kw = capa.k;
            op.paso = capa.paso;
            ops.add(op);
            paso *= capa.paso;
          }
          break;
        }
        case Cubw.APLANAR: {
          exigir(!plano, "FLATTEN sobre un tensor ya plano");
          fc = c;
          fh = h;
          fw = w;
          long total = (long) c * h * w;
          exigir(total <= (1 << 24), "mapa aplanado demasiado grande");
          n = (int) total;
          plano = true;
          primeraDensa = true;
          break;
        }
        case Cubw.LINEAL: {
          exigir(plano, "LINEAR sin FLATTEN previo");
          exigir(capa.entradas == n, "forma de LINEAR incoherente");
          if (evaluada) {
            Op op = new Op();
            op.salidas = capa.salidas;
            op.paso = 1;
            op.activacion = capa.activacion;
            op.b = ampliar(capa.sesgos);
            if (primeraDensa) {
              op.entradas = fc;
              op.kh = fh;
              op.kw = fw;
            } else {
              op.entradas = n;
              op.kh = 1;
              op.kw = 1;
            }
            // conv[o][c][h][w] = lineal[(c·H + h)·W + w][o]
            op.w = new double[capa.pesos.length];
            int porFiltro = op.entradas * op.kh * op.kw;
            for (int o = 0; o < op.salidas; o++) {
              for (int e = 0; e < porFiltro; e++) {
                op.w[o * porFiltro + e] = capa.pesos[e * op.salidas + o];
              }
            }
            ops.add(op);
          }
          n = capa.salidas;
          primeraDensa = false;
          break;
        }
        default:
          throw new IllegalArgumentException("CUBW: tipo de capa desconocido " + capa.tipo);
      }
      exigir(paso <= (1 << 20), "paso total demasiado grande");
      if (i == m.capaSalida) {
        // Sin densa detrás del FLATTEN (o sin FLATTEN) solo vale un mapa 2×1×1.
        boolean dosLogits = plano && !primeraDensa ? n == 2 : c == 2 && h == 1 && w == 1;
        exigir(dosLogits, "la salida de capaSalida no son 2 logits");
      }
    }
    return new ModeloDetector(m, ops, (int) paso);
  }

  private static void exigir(boolean condicion, String mensaje) {
    if (!condicion) {
      throw new IllegalArgumentException("CUBW: " + mensaje);
    }
  }

  private static void finitos(float[] v) {
    for (float x : v) {
      exigir(Float.isFinite(x), "pesos no finitos");
    }
  }

  private static double[] ampliar(float[] v) {
    double[] d = new double[v.length];
    for (int i = 0; i < v.length; i++) {
      d[i] = v[i];
    }
    return d;
  }

  /**
   * Evalúa la red sobre una imagen de 1×alto×ancho (ya normalizada). Devuelve el mapa de 2 canales con los
   * logits; la celda (i, j) corresponde a la ventana con esquina (j·S, i·S).
   */
  public Mapa evaluar(double[] imagen, int alto, int ancho) {
    if (imagen.length != alto * ancho || alto < ventanaAlto || ancho < ventanaAncho) {
      throw new IllegalArgumentException("imagen más chica que la ventana o de tamaño incoherente");
    }
    Mapa x = new Mapa(1, alto, ancho, imagen);
    for (Op op : ops) {
      x = op.pool ? maxpool(op, x) : convolucion(op, x);
    }
    return x;
  }

  private static Mapa maxpool(Op op, Mapa x) {
    int oh = (x.alto - op.kh) / op.paso + 1;
    int ow = (x.ancho - op.kw) / op.paso + 1;
    double[] r = new double[x.canales * oh * ow];
    for (int c = 0; c < x.canales; c++) {
      for (int i = 0; i < oh; i++) {
        for (int j = 0; j < ow; j++) {
          double mayor = Double.NEGATIVE_INFINITY;
          for (int a = 0; a < op.kh; a++) {
            int base = (c * x.alto + i * op.paso + a) * x.ancho + j * op.paso;
            for (int b = 0; b < op.kw; b++) {
              mayor = Math.max(mayor, x.v[base + b]);
            }
          }
          r[(c * oh + i) * ow + j] = mayor;
        }
      }
    }
    return new Mapa(x.canales, oh, ow, r);
  }

  private static Mapa convolucion(Op op, Mapa x) {
    Mapa e = op.relleno > 0 ? rellenar(x, op.relleno) : x;
    int oh = (e.alto - op.kh) / op.paso + 1;
    int ow = (e.ancho - op.kw) / op.paso + 1;
    long total = (long) op.salidas * oh * ow;
    if (total > Integer.MAX_VALUE - 8) {
      throw new IllegalStateException("mapa demasiado grande");
    }
    double[] r = new double[(int) total];
    double[] in = e.v;
    for (int i = 0; i < oh; i++) {
      for (int o = 0; o < op.salidas; o++) {
        int fila = (o * oh + i) * ow;
        double sesgo = op.b[o];
        for (int j = 0; j < ow; j++) {
          r[fila + j] = sesgo;
        }
        for (int c = 0; c < op.entradas; c++) {
          for (int a = 0; a < op.kh; a++) {
            int origen = (c * e.alto + i * op.paso + a) * e.ancho;
            int peso = ((o * op.entradas + c) * op.kh + a) * op.kw;
            int b = 0;
            if (op.paso == 1) {
              for (; b + 3 < op.kw; b += 4) {
                cuatro(r, fila, in, origen + b, ow, op.w[peso + b], op.w[peso + b + 1], op.w[peso + b + 2],
                    op.w[peso + b + 3]);
              }
            }
            for (; b < op.kw; b++) {
              double w = op.w[peso + b];
              int ini = origen + b;
              if (op.paso == 1) {
                for (int j = 0; j < ow; j++) {
                  r[fila + j] += w * in[ini + j];
                }
              } else {
                for (int j = 0; j < ow; j++) {
                  r[fila + j] += w * in[ini + j * op.paso];
                }
              }
            }
          }
        }
        activar(r, fila, ow, op.activacion);
      }
    }
    return new Mapa(op.salidas, oh, ow, r);
  }

  /** Cuatro columnas del kernel de una vez, para releer menos la fila de salida. */
  private static void cuatro(double[] r, int fila, double[] in, int ini, int n, double w0, double w1, double w2,
      double w3) {
    for (int j = 0; j < n; j++) {
      r[fila + j] += w0 * in[ini + j] + w1 * in[ini + j + 1] + w2 * in[ini + j + 2] + w3 * in[ini + j + 3];
    }
  }

  private static Mapa rellenar(Mapa x, int p) {
    int h = x.alto + 2 * p;
    int w = x.ancho + 2 * p;
    double[] r = new double[x.canales * h * w];
    for (int c = 0; c < x.canales; c++) {
      for (int i = 0; i < x.alto; i++) {
        System.arraycopy(x.v, (c * x.alto + i) * x.ancho, r, (c * h + i + p) * w + p, x.ancho);
      }
    }
    return new Mapa(x.canales, h, w, r);
  }

  private static void activar(double[] v, int desde, int n, int activacion) {
    switch (activacion) {
      case Cubw.RELU:
        for (int i = desde; i < desde + n; i++) {
          v[i] = v[i] > 0 ? v[i] : 0;
        }
        break;
      case Cubw.SIGMOIDE:
        for (int i = desde; i < desde + n; i++) {
          v[i] = 1.0 / (1.0 + Math.exp(-v[i]));
        }
        break;
      case Cubw.TANH:
        for (int i = desde; i < desde + n; i++) {
          v[i] = Math.tanh(v[i]);
        }
        break;
      default:
        break;
    }
  }
}
