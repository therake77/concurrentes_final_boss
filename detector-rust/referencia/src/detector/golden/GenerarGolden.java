package detector.golden;

import cc4p1.nn.Layer;
import cc4p1.nn.MatOps;
import cc4p1.nn.Matriz;
import cc4p1.nn.Model;
import cc4p1.train.SGD;
import cc4p1.train.SoftmaxCrossEntropy;
import detector.red.RedClase;
import detector.referencia.Caja;
import detector.referencia.Cubw;
import detector.referencia.DetectorReferencia;
import detector.referencia.Gris;
import detector.referencia.Imagenes;
import detector.referencia.ModeloDetector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Genera los casos golden de {@code pruebas/golden/} (ALGORITMO.md §8). Es determinista y de un solo hilo:
 * volver a correrlo produce los mismos archivos.
 *
 * <p>Los umbrales se eligen para que la comparación no dependa de redondeos: ninguna celda a menos de 1e-3 del
 * umbral, ningún IoU comparado en el NMS a menos de 1e-3 de {@code nmsIoU} y ningún par de candidatas cuyo
 * orden importe con puntuaciones a menos de 2e-5.
 *
 * <p>Uso: {@code GenerarGolden <carpeta de salida>}
 */
public final class GenerarGolden {
  private static final double MARGEN_UMBRAL = 1e-3;
  private static final double MARGEN_IOU = 1e-3;
  private static final double MARGEN_EMPATE = 2e-5;
  private static final int LADO = Sintetico.LADO;

  private GenerarGolden() {
  }

  /** Lo que se observa al detectar con un umbral, para comprobar que el caso cubre lo que promete. */
  private static final class Resumen {
    float umbral;
    int escalas;
    int escalasConCandidatas;
    int candidatas;
    List<Caja> sobrevivientes;
  }

  private interface Propiedad {
    boolean cumple(Resumen r);
  }

  public static void main(String[] args) throws IOException {
    Path salida = Paths.get(args.length > 0 ? args[0] : "pruebas/golden");
    Files.createDirectories(salida);

    byte[] partida = entrenado(RedClase.PARTIDA, 11, 9000, 4, 40f, 1.25f, 0.3f);
    byte[] chica = entrenado("c8k3,p2,c16k4,p2,f,l32,l2", 23, 12000, 5, 40f, 1.25f, 0.3f);

    // 1. Arquitectura de partida, varias escalas y NMS que elimina.
    Random r = new Random(101);
    Gris f = Sintetico.fondo(208, 156, r);
    Sintetico.cara(f, 42, 42, 36, r);
    Sintetico.cara(f, 150, 52, 52, r);
    Sintetico.cara(f, 84, 108, 70, r);
    Sintetico.ruido(f, 3, r);
    caso(salida, "partida-multiescala", partida, f, 0.55, 16,
        s -> s.escalasConCandidatas >= 3 && s.sobrevivientes.size() >= 3 && s.candidatas > s.sobrevivientes.size());

    // 2. Caras pegadas a los bordes: el recorte replica píxeles.
    r = new Random(202);
    f = Sintetico.fondo(160, 120, r);
    Sintetico.cara(f, 19, 21, 40, r);
    Sintetico.cara(f, 138, 96, 44, r);
    Sintetico.ruido(f, 3, r);
    final Gris frameBorde = f;
    caso(salida, "borde-replica", chica, f, 0.50, 8,
        s -> s.sobrevivientes.stream().anyMatch(c -> tocaBorde(frameBorde, c) && necesitaReplica(frameBorde, c)));

    // 3. Más sobrevivientes que max_cajas.
    r = new Random(303);
    f = Sintetico.fondo(224, 140, r);
    Sintetico.cara(f, 36, 40, 40, r);
    Sintetico.cara(f, 112, 38, 46, r);
    Sintetico.cara(f, 188, 44, 40, r);
    Sintetico.cara(f, 74, 102, 50, r);
    Sintetico.cara(f, 160, 100, 44, r);
    Sintetico.ruido(f, 3, r);
    caso(salida, "max-cajas", chica, f, 0.50, 2,
        s -> s.sobrevivientes.size() >= 4 && s.candidatas > s.sobrevivientes.size() + 3);

    // 4. Fondo sin caras: hay escalas pero ninguna celda llega al umbral.
    r = new Random(404);
    f = Sintetico.fondo(160, 120, r);
    caso(salida, "sin-cajas", chica, f, 0.90, 8, s -> s.escalas >= 3 && s.candidatas == 0);

    // 5. Frame más chico que caraMínPx: ninguna escala, 0 cajas y no es un error.
    r = new Random(505);
    f = Sintetico.fondo(38, 38, r);
    Sintetico.cara(f, 19, 19, 30, r);
    caso(salida, "frame-chico", chica, f, 0.50, 4, s -> s.escalas == 0);

    // 6. CONV con relleno y paso 2, tanh y sigmoide, y una capa después de capaSalida que no se evalúa.
    Cubw m = aleatorio("c4k3s2r1t,c6k3r1g,p2s1,f,l10t,l2", 16, 16, 7, 0.0, 20f, 1.6f, 0.45f);
    float[] extra = new float[10];
    for (int i = 0; i < extra.length; i++) {
      extra[i] = i - 4.5f;
    }
    m.capas.add(Cubw.Capa.lineal(Cubw.IDENTIDAD, 2, 5, extra, new float[5]));
    r = new Random(606);
    f = Sintetico.fondo(96, 72, r);
    Sintetico.cara(f, 30, 30, 26, r);
    Sintetico.cara(f, 68, 44, 34, r);
    Sintetico.ruido(f, 5, r);
    caso(salida, "relleno-paso-activaciones", ajustarSalida(m, f), f, 0.85, 8,
        s -> s.escalasConCandidatas >= 2 && s.sobrevivientes.size() >= 2 && s.candidatas > s.sobrevivientes.size());

    // 7. Ventana rectangular (20 de alto × 16 de ancho) y otra cabecera.
    m = aleatorio("c4k3,p2,c6k3,f,l12t,l2", 20, 16, 13, 0.5, 24f, 1.3f, 0.2f);
    r = new Random(707);
    f = Sintetico.fondo(128, 96, r);
    Sintetico.cara(f, 40, 40, 30, r);
    Sintetico.cara(f, 94, 56, 44, r);
    Sintetico.ruido(f, 5, r);
    caso(salida, "ventana-rectangular", ajustarSalida(m, f), f, 0.85, 6,
        s -> s.escalasConCandidatas >= 2 && s.sobrevivientes.size() >= 2 && s.candidatas > s.sobrevivientes.size());
  }

  private static boolean tocaBorde(Gris f, Caja c) {
    return c.x == 0 || c.y == 0 || c.x + c.ancho == f.ancho || c.y + c.alto == f.alto;
  }

  private static boolean necesitaReplica(Gris f, Caja c) {
    int lado = Imagenes.ladoRecorte(c.ancho, c.alto);
    int ox = Math.floorDiv(2 * c.x + c.ancho - lado, 2);
    int oy = Math.floorDiv(2 * c.y + c.alto - lado, 2);
    return ox < 0 || oy < 0 || ox + lado > f.ancho || oy + lado > f.alto;
  }

  private static void caso(Path salida, String nombre, byte[] modelo, Gris frame, double deseado, int maxCajas,
      Propiedad propiedad) throws IOException {
    DetectorReferencia d = DetectorReferencia.cargar(modelo);
    List<DetectorReferencia.MapaPuntuaciones> mapas = new ArrayList<>();
    for (DetectorReferencia.Escala e : d.escalas(frame.ancho, frame.alto)) {
      mapas.add(d.puntuar(frame, e));
    }
    Resumen elegido = null;
    // Umbral deseado y luego cada vez más lejos, de a 0,001.
    for (int paso = 0; paso <= 400 && elegido == null; paso++) {
      for (int signo : new int[] {1, -1}) {
        float t = (float) (deseado + signo * paso * 0.001);
        if (t <= 0.02f || t >= 0.999f) {
          continue;
        }
        Resumen s = evaluar(d, frame, mapas, t);
        if (s != null && propiedad.cumple(s)) {
          elegido = s;
          break;
        }
      }
    }
    if (elegido == null) {
      throw new IllegalStateException("ningún umbral sirve para el caso " + nombre + ": "
          + diagnostico(d, frame, mapas, (float) deseado));
    }
    CasoGolden g = new CasoGolden();
    g.modelo = modelo;
    g.frame = frame;
    g.umbral = elegido.umbral;
    g.maxCajas = maxCajas;
    g.calcular();
    Path carpeta = salida.resolve(nombre);
    g.escribir(carpeta);
    String error = CasoGolden.leer(carpeta).comprobar();
    if (!error.isEmpty()) {
      throw new IllegalStateException(nombre + ": " + error);
    }
    long bytes = 0;
    for (String a : new String[] {"modelo.cubw", "frame.gris", "esperado.bin"}) {
      bytes += Files.size(carpeta.resolve(a));
    }
    if (bytes >= 300_000) {
      throw new IllegalStateException(nombre + " pesa " + bytes + " bytes (límite 300 KB)");
    }
    System.out.printf("%-28s %dx%d umbral=%.4f escalas=%d (con candidatas %d) candidatas=%d sobrevivientes=%d "
        + "max=%d n=%d %d KB%n", nombre, frame.ancho, frame.alto, elegido.umbral, elegido.escalas,
        elegido.escalasConCandidatas, elegido.candidatas, elegido.sobrevivientes.size(), maxCajas, g.cajas.size(),
        bytes / 1024);
    for (Caja c : g.cajas) {
      System.out.println("      " + c);
    }
  }

  private static String diagnostico(DetectorReferencia d, Gris frame,
      List<DetectorReferencia.MapaPuntuaciones> mapas, float t) {
    List<Caja> candidatas = new ArrayList<>();
    float mayor = 0;
    for (DetectorReferencia.MapaPuntuaciones m : mapas) {
      d.candidatasDe(frame, m, t, candidatas);
      for (float p : m.p) {
        mayor = Math.max(mayor, p);
      }
    }
    return "con " + t + ": " + candidatas.size() + " candidatas, "
        + DetectorReferencia.nms(candidatas, d.modelo.nmsIoU, 10000, null) + ", máxima puntuación " + mayor;
  }

  /** Detección con un umbral; null si el resultado queda demasiado cerca de algún límite. */
  private static Resumen evaluar(DetectorReferencia d, Gris frame,
      List<DetectorReferencia.MapaPuntuaciones> mapas, float t) {
    Resumen s = new Resumen();
    s.umbral = t;
    s.escalas = mapas.size();
    List<Caja> candidatas = new ArrayList<>();
    for (DetectorReferencia.MapaPuntuaciones m : mapas) {
      for (float p : m.p) {
        if (Math.abs(p - (double) t) < MARGEN_UMBRAL) {
          return null;
        }
      }
      int antes = candidatas.size();
      d.candidatasDe(frame, m, t, candidatas);
      if (candidatas.size() > antes) {
        s.escalasConCandidatas++;
      }
    }
    s.candidatas = candidatas.size();
    double[] margenIoU = {1.0};
    double nmsIoU = d.modelo.nmsIoU;
    s.sobrevivientes = DetectorReferencia.nms(candidatas, nmsIoU, Integer.MAX_VALUE,
        iou -> margenIoU[0] = Math.min(margenIoU[0], Math.abs(iou - nmsIoU)));
    if (margenIoU[0] < MARGEN_IOU) {
      return null;
    }
    List<Caja> orden = new ArrayList<>(candidatas);
    orden.sort((a, b) -> Float.compare(b.puntuacion, a.puntuacion));
    for (int i = 0; i < orden.size(); i++) {
      for (int j = i + 1; j < orden.size()
          && orden.get(i).puntuacion - orden.get(j).puntuacion < MARGEN_EMPATE; j++) {
        boolean seDisputan = Caja.iou(orden.get(i), orden.get(j)) > nmsIoU;
        boolean ambasSalen = s.sobrevivientes.contains(orden.get(i)) && s.sobrevivientes.contains(orden.get(j));
        if (seDisputan || ambasSalen) {
          return null;
        }
      }
    }
    return s;
  }

  /** Red con pesos al azar (la inicialización del framework) en la forma del archivo. */
  private static Cubw aleatorio(String arquitectura, int alto, int ancho, int semilla, double media, float cara,
      float factor, float iou) {
    Model modelo = RedClase.construir(arquitectura, alto, ancho, semilla, new MatOps(1));
    Random r = new Random(semilla);
    for (Layer capa : modelo.getLayers()) {
      if (capa.hasParams()) {
        double[] b = capa.paramBias().data;
        for (int i = 0; i < b.length; i++) {
          b[i] = r.nextDouble() * 0.2 - 0.1;
        }
        double[] w = capa.paramWeights().data;
        for (int i = 0; i < w.length; i++) {
          w[i] *= 2.0;
        }
      }
    }
    return RedClase.aCubw(modelo, alto, ancho, media, cara, factor, iou);
  }

  /**
   * Con pesos al azar las puntuaciones quedan pegadas a 0,5: se escala y desplaza la capa de salida para que,
   * en este frame, se repartan por (0, 1) sin saturar.
   */
  private static byte[] ajustarSalida(Cubw m, Gris frame) {
    DetectorReferencia d = DetectorReferencia.cargar(m.escribir());
    List<Double> diferencias = new ArrayList<>();
    for (DetectorReferencia.Escala e : d.escalas(frame.ancho, frame.alto)) {
      double[] x = Imagenes.reducir(frame, e.rw, e.rh);
      for (int i = 0; i < x.length; i++) {
        x[i] /= 255.0;
      }
      ModeloDetector.Mapa mapa = d.modelo.evaluar(x, e.rh, e.rw);
      int n = mapa.alto * mapa.ancho;
      for (int i = 0; i < n; i++) {
        diferencias.add(mapa.v[n + i] - mapa.v[i]);
      }
    }
    double[] v = diferencias.stream().mapToDouble(Double::doubleValue).sorted().toArray();
    double centro = v[(int) (v.length * 0.9)];
    double escala = 4.0 / Math.max(1e-6, Math.max(v[v.length - 1] - centro, centro - v[0]));
    Cubw.Capa salida = m.capas.get(m.capaSalida);
    for (int i = 0; i < salida.pesos.length; i++) {
      salida.pesos[i] *= (float) escala;
    }
    salida.sesgos[0] *= (float) escala;
    salida.sesgos[1] *= (float) escala;
    // El logit de "cara" menos el centro: el percentil 90 queda en p = 0,5.
    salida.sesgos[1] -= (float) (centro * escala);
    return m.escribir();
  }

  /** Entrena un detector pequeño con muestras sintéticas y le baja la temperatura para que no sature. */
  private static byte[] entrenado(String arquitectura, int semilla, int muestras, int epocas, float cara,
      float factor, float iou) {
    long inicio = System.nanoTime();
    Model modelo = RedClase.construir(arquitectura, LADO, LADO, semilla, new MatOps(1));
    Random r = new Random(semilla * 7919L);
    byte[][] x = new byte[muestras][];
    int[] y = new int[muestras];
    for (int i = 0; i < muestras; i++) {
      y[i] = i % 3 == 0 ? 1 : 0;
      x[i] = Sintetico.muestra(y[i] == 1, LADO, r);
    }
    SGD sgd = new SGD(0.9, 5e-4);
    int lote = 16;
    int[] orden = new int[muestras];
    for (int i = 0; i < muestras; i++) {
      orden[i] = i;
    }
    for (int epoca = 0; epoca < epocas; epoca++) {
      for (int i = muestras - 1; i > 0; i--) {
        int j = r.nextInt(i + 1);
        int t = orden[i];
        orden[i] = orden[j];
        orden[j] = t;
      }
      double lr = epoca < epocas - 1 ? 0.02 : 0.004;
      double perdida = 0;
      int aciertos = 0;
      for (int ini = 0; ini + lote <= muestras; ini += lote) {
        modelo.zeroGrad();
        for (int k = ini; k < ini + lote; k++) {
          int s = orden[k];
          Matriz logits = modelo.forward(entrada(x[s]));
          modelo.backward(SoftmaxCrossEntropy.grad(logits, y[s]));
          modelo.accumulateGrad();
          perdida += SoftmaxCrossEntropy.loss(logits, y[s]);
          aciertos += SoftmaxCrossEntropy.argmax(logits) == y[s] ? 1 : 0;
        }
        for (Layer capa : modelo.getLayers()) {
          if (capa.hasParams()) {
            escalar(capa.gradWeights(), 1.0 / lote);
            escalar(capa.gradBias(), 1.0 / lote);
            sgd.step(capa.paramWeights(), capa.gradWeights(), lr);
            sgd.step(capa.paramBias(), capa.gradBias(), lr);
          }
        }
      }
      System.out.printf("  %s época %d: pérdida %.4f, aciertos %.4f%n", arquitectura, epoca + 1,
          perdida / muestras, aciertos / (double) muestras);
    }
    // Temperatura: la mayor diferencia de logits queda en 5, así las puntuaciones no saturan en 1,0.
    double mayor = 0;
    for (int i = 0; i < Math.min(600, muestras); i++) {
      double[] l = modelo.forward(entrada(x[i])).data;
      mayor = Math.max(mayor, Math.abs(l[1] - l[0]));
    }
    List<Layer> capas = modelo.getLayers();
    Layer ultima = capas.get(capas.size() - 1);
    escalar(ultima.paramWeights(), 5.0 / mayor);
    escalar(ultima.paramBias(), 5.0 / mayor);
    System.out.printf("  entrenado en %.1f s (temperatura %.2f)%n", (System.nanoTime() - inicio) / 1e9, mayor / 5.0);
    return RedClase.aCubw(modelo, LADO, LADO, 0.5, cara, factor, iou).escribir();
  }

  private static Matriz entrada(byte[] pixeles) {
    double[] v = new double[pixeles.length];
    for (int i = 0; i < v.length; i++) {
      v[i] = (pixeles[i] & 0xFF) / 255.0 - 0.5;
    }
    return new Matriz(v, 1, v.length);
  }

  private static void escalar(Matriz m, double s) {
    double[] d = m.data;
    for (int i = 0; i < d.length; i++) {
      d[i] *= s;
    }
  }
}
