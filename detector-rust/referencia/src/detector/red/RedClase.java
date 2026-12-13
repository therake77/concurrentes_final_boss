package detector.red;

import cc4p1.nn.ConvLayer;
import cc4p1.nn.FlattenLayer;
import cc4p1.nn.Layer;
import cc4p1.nn.LinearLayer;
import cc4p1.nn.MatOps;
import cc4p1.nn.Matriz;
import cc4p1.nn.MaxPoolLayer;
import cc4p1.nn.Model;
import detector.referencia.Cubw;
import java.util.ArrayList;
import java.util.List;

/**
 * Puente entre el framework de clase (D-25) y el archivo CUBW v2: construir una red desde una descripción
 * corta, exportarla y volver a cargarla.
 *
 * <p>Descripción: capas separadas por comas.
 * <ul>
 *   <li>{@code cN kK [sS] [rR]}: convolución de N filtros K×K, paso S (1) y relleno R (0). Ej.: {@code c16k3}.
 *   <li>{@code pK [sS]}: max pooling K×K, paso S (K).
 *   <li>{@code f}: aplanar.
 *   <li>{@code lN}: densa de N salidas.
 * </ul>
 * CONV y densas llevan ReLU salvo la última densa (identidad: logits). Un sufijo {@code t} (tanh),
 * {@code g} (sigmoide) o {@code i} (identidad) cambia la activación.
 */
public final class RedClase {
  /** Arquitectura de partida (ALGORITMO.md §9). */
  public static final String PARTIDA = "c16k3,p2,c32k4,p2,f,l64,l2";

  private RedClase() {
  }

  /** Construye e inicializa (con la inicialización del framework) una red para entrada 1×alto×ancho. */
  public static Model construir(String descripcion, int alto, int ancho, int semilla, MatOps ops) {
    String[] partes = descripcion.trim().split("\\s*,\\s*");
    int ultimaDensa = -1;
    for (int i = 0; i < partes.length; i++) {
      if (partes[i].startsWith("l")) {
        ultimaDensa = i;
      }
    }
    Model modelo = new Model(semilla);
    int c = 1;
    int h = alto;
    int w = ancho;
    int n = 0;
    boolean plano = false;
    for (int i = 0; i < partes.length; i++) {
      String p = partes[i];
      MatOps.Activation act = i == ultimaDensa ? MatOps.Activation.LINEAR : MatOps.Activation.RELU;
      char fin = p.charAt(p.length() - 1);
      if (p.length() > 1 && (fin == 't' || fin == 'g' || fin == 'i')) {
        act = fin == 't' ? MatOps.Activation.TANH
            : fin == 'g' ? MatOps.Activation.SIGMOID : MatOps.Activation.LINEAR;
        p = p.substring(0, p.length() - 1);
      }
      char tipo = p.charAt(0);
      if (tipo == 'c' && !plano) {
        int salidas = campo(p, 'c', -1);
        int k = campo(p, 'k', -1);
        int s = campo(p, 's', 1);
        int r = campo(p, 'r', 0);
        if (h + 2 * r < k || w + 2 * r < k) {
          throw new IllegalArgumentException("kernel mayor que la entrada en " + partes[i]);
        }
        modelo.add(new ConvLayer(c, h, w, salidas, k, s, r, act, ops));
        c = salidas;
        h = (h + 2 * r - k) / s + 1;
        w = (w + 2 * r - k) / s + 1;
      } else if (tipo == 'p' && !plano) {
        int k = campo(p, 'p', -1);
        int s = campo(p, 's', k);
        if (h < k || w < k) {
          throw new IllegalArgumentException("pooling mayor que la entrada en " + partes[i]);
        }
        modelo.add(new MaxPoolLayer(c, h, w, k, s));
        h = (h - k) / s + 1;
        w = (w - k) / s + 1;
      } else if (tipo == 'f' && !plano) {
        modelo.add(new FlattenLayer());
        n = c * h * w;
        plano = true;
      } else if (tipo == 'l' && plano) {
        int salidas = campo(p, 'l', -1);
        modelo.add(new LinearLayer(n, salidas, act, ops));
        n = salidas;
      } else {
        throw new IllegalArgumentException("capa no válida en esa posición: " + partes[i]);
      }
    }
    return modelo;
  }

  private static int campo(String p, char letra, int porDefecto) {
    int i = p.indexOf(letra);
    if (i < 0) {
      if (porDefecto < 0) {
        throw new IllegalArgumentException("falta '" + letra + "' en " + p);
      }
      return porDefecto;
    }
    int j = i + 1;
    while (j < p.length() && Character.isDigit(p.charAt(j))) {
      j++;
    }
    return Integer.parseInt(p.substring(i + 1, j));
  }

  /**
   * Exporta la red como detector CUBW v2 (cabecera con ventana, caraMínPx, factorEscala y nmsIoU;
   * capaSalida = última capa).
   *
   * @param media la red se entrenó con entradas {@code píxel/255 − media}; la resta se absorbe en los sesgos
   *     de la primera capa con parámetros, así el archivo espera {@code píxel/255} (normalización 0)
   */
  public static Cubw aCubw(Model modelo, int alto, int ancho, double media, float caraMinPx, float factorEscala,
      float nmsIoU) {
    Cubw m = new Cubw();
    m.tipoModelo = 1;
    m.canales = 1;
    m.alto = alto;
    m.ancho = ancho;
    m.normalizacion = 0;
    m.salidaNormalizada = 0;
    m.capaSalida = modelo.getLayers().size() - 1;
    m.caraMinPx = caraMinPx;
    m.factorEscala = factorEscala;
    m.nmsIoU = nmsIoU;
    boolean primera = true;
    for (Layer capa : modelo.getLayers()) {
      if (capa instanceof ConvLayer) {
        ConvLayer c = (ConvLayer) capa;
        double[] w = c.getKernel().data;
        double[] b = c.getBias().data.clone();
        if (primera && media != 0) {
          if (c.getPadding() != 0) {
            throw new IllegalStateException("la media no se puede absorber en una CONV con relleno");
          }
          int porFiltro = w.length / b.length;
          for (int o = 0; o < b.length; o++) {
            double suma = 0;
            for (int e = 0; e < porFiltro; e++) {
              suma += w[o * porFiltro + e];
            }
            b[o] -= media * suma;
          }
        }
        primera = false;
        m.capas.add(Cubw.Capa.conv(c.getActivation().ordinal(), c.getInChannels(), c.getInHeight(), c.getInWidth(),
            b.length, c.getKernelSize(), c.getStride(), c.getPadding(), aFloat(w), aFloat(b)));
      } else if (capa instanceof LinearLayer) {
        LinearLayer l = (LinearLayer) capa;
        Matriz w = l.getWeights();
        double[] b = l.getBias().data.clone();
        if (primera && media != 0) {
          for (int o = 0; o < b.length; o++) {
            double suma = 0;
            for (int e = 0; e < w.n_rows; e++) {
              suma += w.data[e * w.n_cols + o];
            }
            b[o] -= media * suma;
          }
        }
        primera = false;
        m.capas.add(Cubw.Capa.lineal(l.getActivation().ordinal(), w.n_rows, w.n_cols, aFloat(w.data), aFloat(b)));
      } else if (capa instanceof MaxPoolLayer) {
        MaxPoolLayer p = (MaxPoolLayer) capa;
        m.capas.add(Cubw.Capa.maxpool(p.getChannels(), p.getInHeight(), p.getInWidth(), p.getKernelSize(),
            p.getStride()));
      } else if (capa instanceof FlattenLayer) {
        m.capas.add(Cubw.Capa.aplanar());
      } else {
        throw new IllegalStateException("capa desconocida " + capa.getClass());
      }
    }
    return m;
  }

  /** Carga en el framework de clase las capas {@code 0..capaSalida} de un CUBW. */
  public static Model desdeCubw(Cubw m, MatOps ops) {
    List<Layer> capas = new ArrayList<>();
    for (int i = 0; i <= m.capaSalida; i++) {
      Cubw.Capa c = m.capas.get(i);
      if (c.tipo == Cubw.CONV) {
        ConvLayer l = new ConvLayer(c.canales, c.alto, c.ancho, c.salidas, c.k, c.paso, c.relleno,
            MatOps.Activation.values()[c.activacion], ops);
        copiar(c.pesos, l.getKernel());
        copiar(c.sesgos, l.getBias());
        capas.add(l);
      } else if (c.tipo == Cubw.LINEAL) {
        LinearLayer l = new LinearLayer(c.entradas, c.salidas, MatOps.Activation.values()[c.activacion], ops);
        copiar(c.pesos, l.getWeights());
        copiar(c.sesgos, l.getBias());
        capas.add(l);
      } else if (c.tipo == Cubw.MAXPOOL) {
        capas.add(new MaxPoolLayer(c.canales, c.alto, c.ancho, c.k, c.paso));
      } else {
        capas.add(new FlattenLayer());
      }
    }
    return Model.of(capas);
  }

  private static float[] aFloat(double[] v) {
    float[] f = new float[v.length];
    for (int i = 0; i < v.length; i++) {
      f[i] = (float) v[i];
    }
    return f;
  }

  private static void copiar(float[] origen, Matriz destino) {
    if (origen.length != destino.data.length) {
      throw new IllegalArgumentException("tamaño de parámetros incoherente");
    }
    for (int i = 0; i < origen.length; i++) {
      destino.data[i] = origen[i];
    }
  }
}
