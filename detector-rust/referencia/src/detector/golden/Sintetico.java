package detector.golden;

import detector.referencia.Gris;
import detector.referencia.Imagenes;
import java.util.Random;

/**
 * Imágenes sintéticas deterministas (según la semilla del {@link Random}) para los golden y las pruebas: una
 * "cara" es un óvalo claro con dos ojos y boca oscuros. La caja anotada de una cara de tamaño {@code s} es el
 * cuadrado de lado {@code s} centrado en ella.
 */
public final class Sintetico {
  public static final int LADO = 24;

  private Sintetico() {
  }

  /** Fondo con degradado, ruido y figuras sueltas. */
  public static Gris fondo(int ancho, int alto, Random r) {
    Gris g = new Gris(ancho, alto);
    double base = 40 + r.nextInt(120);
    double gx = (r.nextDouble() - 0.5) * 80.0 / ancho;
    double gy = (r.nextDouble() - 0.5) * 80.0 / alto;
    for (int y = 0; y < alto; y++) {
      for (int x = 0; x < ancho; x++) {
        g.poner(x, y, (int) (base + gx * x + gy * y));
      }
    }
    int figuras = 3 + r.nextInt(6 + ancho * alto / 4000);
    for (int f = 0; f < figuras; f++) {
      int cx = r.nextInt(ancho);
      int cy = r.nextInt(alto);
      double rx = 2 + r.nextInt(Math.max(3, ancho / 6));
      double ry = 2 + r.nextInt(Math.max(3, alto / 6));
      int tono = r.nextInt(256);
      if (r.nextBoolean()) {
        ovalo(g, cx, cy, rx, ry, tono);
      } else {
        for (int y = (int) Math.max(0, cy - ry); y < Math.min(alto, cy + ry); y++) {
          for (int x = (int) Math.max(0, cx - rx); x < Math.min(ancho, cx + rx); x++) {
            g.poner(x, y, tono);
          }
        }
      }
    }
    ruido(g, 6, r);
    return g;
  }

  /** Óvalo con bordes suavizados (4 muestras por píxel). */
  public static void ovalo(Gris g, double cx, double cy, double rx, double ry, int tono) {
    for (int y = (int) Math.max(0, Math.floor(cy - ry)); y <= Math.min(g.alto - 1, Math.ceil(cy + ry)); y++) {
      for (int x = (int) Math.max(0, Math.floor(cx - rx)); x <= Math.min(g.ancho - 1, Math.ceil(cx + rx)); x++) {
        int dentro = 0;
        for (int sy = 0; sy < 2; sy++) {
          for (int sx = 0; sx < 2; sx++) {
            double dx = (x + 0.25 + 0.5 * sx - cx) / rx;
            double dy = (y + 0.25 + 0.5 * sy - cy) / ry;
            if (dx * dx + dy * dy <= 1) {
              dentro++;
            }
          }
        }
        if (dentro > 0) {
          g.poner(x, y, (g.pixel(x, y) * (4 - dentro) + tono * dentro) / 4);
        }
      }
    }
  }

  public static void cara(Gris g, double cx, double cy, double s, Random r) {
    int piel = 175 + r.nextInt(40);
    int oscuro = 30 + r.nextInt(40);
    ovalo(g, cx, cy, 0.40 * s, 0.50 * s, piel);
    ovalo(g, cx - 0.18 * s, cy - 0.12 * s, 0.09 * s, 0.07 * s, oscuro);
    ovalo(g, cx + 0.18 * s, cy - 0.12 * s, 0.09 * s, 0.07 * s, oscuro);
    ovalo(g, cx, cy + 0.07 * s, 0.045 * s, 0.10 * s, piel - 45);
    ovalo(g, cx, cy + 0.25 * s, 0.18 * s, 0.055 * s, oscuro + 20);
  }

  public static void ruido(Gris g, int amplitud, Random r) {
    for (int y = 0; y < g.alto; y++) {
      for (int x = 0; x < g.ancho; x++) {
        g.poner(x, y, g.pixel(x, y) + r.nextInt(2 * amplitud + 1) - amplitud);
      }
    }
  }

  /**
   * Muestra de entrenamiento de 24×24 (o del tamaño de ventana pedido), preparada como en ALGORITMO.md §10.
   *
   * @param esCara true: cara centrada con un poco de variación; false: fondo, figura distractora o una cara
   *     mal encuadrada (corrida o a una escala que no corresponde)
   */
  public static byte[] muestra(boolean esCara, int destino, Random r) {
    int lado = 120;
    Gris g = fondo(lado, lado, r);
    double s = 28 + r.nextInt(30);
    double cx = lado / 2.0 + r.nextInt(9) - 4;
    double cy = lado / 2.0 + r.nextInt(9) - 4;
    double cajaX = cx - s / 2;
    double cajaY = cy - s / 2;
    double cajaS = s;
    if (esCara) {
      cara(g, cx, cy, s, r);
      ruido(g, 4, r);
      cajaX += (r.nextDouble() - 0.5) * 0.12 * s;
      cajaY += (r.nextDouble() - 0.5) * 0.12 * s;
      cajaS *= 0.9 + 0.2 * r.nextDouble();
    } else {
      int clase = r.nextInt(10);
      if (clase < 4) {
        // fondo puro
        cajaX = r.nextInt(lado - (int) s);
        cajaY = r.nextInt(lado - (int) s);
      } else if (clase < 6) {
        // distractor: óvalo claro sin rasgos o con un solo rasgo
        ovalo(g, cx, cy, 0.40 * s, 0.50 * s, 175 + r.nextInt(40));
        if (r.nextBoolean()) {
          ovalo(g, cx + (r.nextDouble() - 0.5) * 0.4 * s, cy + (r.nextDouble() - 0.5) * 0.4 * s, 0.09 * s,
              0.08 * s, 30 + r.nextInt(40));
        }
      } else if (clase < 8) {
        // cara corrida
        cara(g, cx, cy, s, r);
        double angulo = r.nextDouble() * 2 * Math.PI;
        double d = (0.45 + 0.7 * r.nextDouble()) * s;
        cajaX += Math.cos(angulo) * d;
        cajaY += Math.sin(angulo) * d;
      } else {
        // cara a otra escala: la ventana ve un pedazo o la cara diminuta
        cara(g, cx, cy, s, r);
        cajaS = r.nextBoolean() ? s * (0.3 + 0.25 * r.nextDouble()) : s * (1.9 + 0.8 * r.nextDouble());
        cajaX = cx - cajaS / 2 + (r.nextDouble() - 0.5) * 0.2 * s;
        cajaY = cy - cajaS / 2 + (r.nextDouble() - 0.5) * 0.2 * s;
      }
    }
    int n = (int) Math.round(cajaS);
    return Imagenes.recorte(g, (int) Math.round(cajaX), (int) Math.round(cajaY), n, n, destino);
  }
}
