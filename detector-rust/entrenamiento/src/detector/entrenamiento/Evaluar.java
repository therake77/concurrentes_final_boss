package detector.entrenamiento;

import detector.referencia.Caja;
import detector.referencia.DetectorReferencia;
import detector.referencia.Gris;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Recall y falsos positivos por imagen del detector completo (multiescala + NMS) sobre imágenes anotadas.
 *
 * <p>Cara objetivo: cumple D-33 y su cuadrado de 1,2 veces mide al menos {@code caraMínPx}. Una detección
 * acierta con IoU ≥ {@code --iou} contra ese cuadrado; otra sobre una cara ya hallada cuenta como falso
 * positivo (y aparte como duplicado). Las demás caras anotadas se ignoran: detectarlas no suma ni resta.
 *
 * <pre>
 * Evaluar --modelo m.cubw --anotaciones gt.txt --imagenes carpeta
 *         [--particion j.json --parte validacion] [--max-imagenes 500] [--escalar 640x480]
 *         [--caras 1-5] [--iou 0.5] [--umbrales 0.5,0.8,0.9] [--hilos 8] [--semilla 1]
 * </pre>
 *
 * <p>Hilos: cada uno procesa una imagen entera; el detector es inmutable. Sin candados.
 */
public final class Evaluar {
  static final int ACIERTO = 1;
  static final int FALSO = 0;
  static final int DUPLICADO = 2;
  static final int IGNORADA = -1;

  private Evaluar() {
  }

  /** Detecciones clasificadas de una imagen. */
  static final class Resultado {
    float[] puntuaciones;
    int[] clases;
    int objetivos;
    double milisegundos;
    int candidatas;
  }

  /** Emparejamiento voraz por puntuación. {@code detecciones} ya viene ordenada y con NMS. */
  static Resultado clasificar(List<Caja> detecciones, List<Caja> objetivos, List<Caja> ignoradas, double iouAcierto) {
    Resultado r = new Resultado();
    r.puntuaciones = new float[detecciones.size()];
    r.clases = new int[detecciones.size()];
    r.objetivos = objetivos.size();
    boolean[] hallada = new boolean[objetivos.size()];
    for (int d = 0; d < detecciones.size(); d++) {
      Caja det = detecciones.get(d);
      int libre = -1;
      double mejorLibre = 0;
      int cualquiera = -1;
      double mejor = 0;
      for (int k = 0; k < objetivos.size(); k++) {
        double iou = Caja.iou(det, objetivos.get(k));
        if (iou > mejor) {
          mejor = iou;
          cualquiera = k;
        }
        if (!hallada[k] && iou > mejorLibre) {
          mejorLibre = iou;
          libre = k;
        }
      }
      int clase = FALSO;
      if (libre >= 0 && mejorLibre >= iouAcierto) {
        hallada[libre] = true;
        clase = ACIERTO;
      } else if (cualquiera >= 0 && mejor >= 0.3 && hallada[cualquiera]) {
        clase = DUPLICADO;
      } else {
        for (Caja i : ignoradas) {
          if (Caja.iou(det, i) >= 0.3) {
            clase = IGNORADA;
            break;
          }
        }
      }
      r.puntuaciones[d] = det.puntuacion;
      r.clases[d] = clase;
    }
    return r;
  }

  /** Reducción con filtro triangular (con antialias), como la que haría una cámara de menor resolución. */
  static Gris reescalar(Gris src, int nw, int nh) {
    double[] intermedio = new double[nw * src.alto];
    double[] fila = new double[src.ancho];
    for (int y = 0; y < src.alto; y++) {
      for (int x = 0; x < src.ancho; x++) {
        fila[x] = src.pixel(x, y);
      }
      filtrar(fila, src.ancho, intermedio, y * nw, 1, nw);
    }
    Gris r = new Gris(nw, nh);
    double[] columna = new double[src.alto];
    double[] destino = new double[nh];
    for (int x = 0; x < nw; x++) {
      for (int y = 0; y < src.alto; y++) {
        columna[y] = intermedio[y * nw + x];
      }
      filtrar(columna, src.alto, destino, 0, 1, nh);
      for (int y = 0; y < nh; y++) {
        r.poner(x, y, (int) Math.floor(destino[y] + 0.5));
      }
    }
    return r;
  }

  private static void filtrar(double[] origen, int n, double[] destino, int desde, int salto, int m) {
    double razon = n / (double) m;
    double soporte = Math.max(razon, 1.0);
    for (int i = 0; i < m; i++) {
      double centro = (i + 0.5) * razon;
      int a = Math.max(0, (int) Math.floor(centro - soporte));
      int b = Math.min(n, (int) Math.ceil(centro + soporte));
      double suma = 0;
      double pesos = 0;
      for (int k = a; k < b; k++) {
        double w = Math.max(0, 1 - Math.abs((k + 0.5 - centro) / soporte));
        suma += w * origen[k];
        pesos += w;
      }
      destino[desde + i * salto] = suma / pesos;
    }
  }

  /** Frame (quizá reescalado) y sus caras objetivo e ignoradas, o null si no tiene ninguna objetivo. */
  private static final class Caso {
    Gris frame;
    final List<Caja> objetivos = new ArrayList<>();
    final List<Caja> ignoradas = new ArrayList<>();
  }

  private static Caso preparar(Path archivo, List<Wider.Cara> caras, int maxAncho, int maxAlto, float caraMin)
      throws IOException {
    Caso c = new Caso();
    Gris g = Gris.leer(archivo.toFile());
    double fx = 1;
    double fy = 1;
    if (maxAncho > 0) {
      double f = Math.min(1.0, Math.min(maxAncho / (double) g.ancho, maxAlto / (double) g.alto));
      if (f < 1.0) {
        int nw = (int) Math.round(g.ancho * f);
        int nh = (int) Math.round(g.alto * f);
        fx = nw / (double) g.ancho;
        fy = nh / (double) g.alto;
        g = reescalar(g, nw, nh);
      }
    }
    c.frame = g;
    for (Wider.Cara original : caras) {
      Wider.Cara e = new Wider.Cara((int) Math.round(original.x * fx), (int) Math.round(original.y * fy),
          (int) Math.round(original.ancho * fx), (int) Math.round(original.alto * fy), original.desenfoque,
          original.invalida, original.oclusion);
      if (e.ancho <= 0 || e.alto <= 0) {
        continue;
      }
      if (original.esPositiva() && 1.2 * Math.max(e.ancho, e.alto) >= caraMin) {
        c.objetivos.add(e.cuadrado());
      } else {
        c.ignoradas.add(e.caja());
        c.ignoradas.add(e.cuadrado());
      }
    }
    return c.objetivos.isEmpty() ? null : c;
  }

  public static void main(String[] args) throws IOException, InterruptedException, ExecutionException {
    Opciones o = new Opciones(args);
    Path rutaModelo = o.ruta("modelo");
    Path gt = o.ruta("anotaciones");
    Path carpeta = o.ruta("imagenes");
    int maxImagenes = o.entero("max-imagenes", 500);
    String escalar = o.texto("escalar", "");
    String rango = o.texto("caras", "");
    double iouAcierto = o.decimal("iou", 0.5);
    String textoUmbrales = o.texto("umbrales", "0.5,0.7,0.8,0.9,0.95,0.98,0.99,0.995,0.999");
    int hilos = o.entero("hilos", Math.min(8, Runtime.getRuntime().availableProcessors()));
    long semilla = o.entero("semilla", 1);
    Map<String, List<Wider.Cara>> anotaciones = Wider.anotaciones(gt);
    List<String> imagenes = Wider.elegir(o, anotaciones, semilla);
    o.comprobar();

    int maxAncho = 0;
    int maxAlto = 0;
    if (!escalar.isEmpty()) {
      String[] p = escalar.split("x");
      maxAncho = Integer.parseInt(p[0]);
      maxAlto = Integer.parseInt(p[1]);
    }
    int minCaras = 1;
    int maxCaras = Integer.MAX_VALUE;
    if (!rango.isEmpty()) {
      String[] p = rango.split("-");
      minCaras = Integer.parseInt(p[0]);
      maxCaras = Integer.parseInt(p[1]);
    }
    float[] umbrales = new float[textoUmbrales.split(",").length];
    for (int i = 0; i < umbrales.length; i++) {
      umbrales[i] = Float.parseFloat(textoUmbrales.split(",")[i]);
    }
    Arrays.sort(umbrales);

    DetectorReferencia d = DetectorReferencia.cargar(Files.readAllBytes(rutaModelo));
    float minimo = umbrales[0];
    List<Resultado> resultados = new ArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(hilos);
    final int anchoLimite = maxAncho;
    final int altoLimite = maxAlto;
    try {
      int siguiente = 0;
      List<String> candidatas = new ArrayList<>();
      for (String nombre : imagenes) {
        int n = anotaciones.getOrDefault(nombre, new ArrayList<>()).size();
        if (n >= minCaras && n <= maxCaras) {
          candidatas.add(nombre);
        }
      }
      // Por tandas: las imágenes sin caras objetivo se saltan y no cuentan para el máximo.
      while (siguiente < candidatas.size() && resultados.size() < maxImagenes) {
        List<Future<Resultado>> tanda = new ArrayList<>();
        for (int i = 0; i < 4 * hilos && siguiente < candidatas.size(); i++) {
          String nombre = candidatas.get(siguiente++);
          tanda.add(pool.submit(() -> {
            Caso c = preparar(carpeta.resolve(nombre), anotaciones.get(nombre), anchoLimite, altoLimite,
                d.modelo.caraMinPx);
            if (c == null) {
              return null;
            }
            long t0 = System.nanoTime();
            List<Caja> cand = d.candidatas(c.frame, minimo);
            // NMS con el umbral más bajo: filtrar después por puntuación da lo mismo que usar ese umbral.
            List<Caja> det = DetectorReferencia.nms(cand, d.modelo.nmsIoU, Integer.MAX_VALUE, null);
            Resultado r = clasificar(det, c.objetivos, c.ignoradas, iouAcierto);
            r.milisegundos = (System.nanoTime() - t0) / 1e6;
            r.candidatas = cand.size();
            return r;
          }));
        }
        for (Future<Resultado> f : tanda) {
          Resultado r = f.get();
          if (r != null && resultados.size() < maxImagenes) {
            resultados.add(r);
          }
        }
      }
    } finally {
      pool.shutdownNow();
    }
    informar(resultados, umbrales, iouAcierto);
  }

  /** {recall, falsos positivos por imagen, duplicados por imagen, precisión} con puntuación ≥ umbral. */
  static double[] resumen(List<Resultado> resultados, float umbral) {
    long aciertos = 0;
    long falsos = 0;
    long duplicados = 0;
    long objetivos = 0;
    for (Resultado r : resultados) {
      objetivos += r.objetivos;
      for (int i = 0; i < r.clases.length; i++) {
        if (r.puntuaciones[i] >= umbral) {
          aciertos += r.clases[i] == ACIERTO ? 1 : 0;
          falsos += r.clases[i] == FALSO ? 1 : 0;
          duplicados += r.clases[i] == DUPLICADO ? 1 : 0;
        }
      }
    }
    double n = Math.max(1, resultados.size());
    return new double[] {aciertos / (double) Math.max(1, objetivos), (falsos + duplicados) / n, duplicados / n,
        aciertos / (double) Math.max(1, aciertos + falsos + duplicados)};
  }

  private static void informar(List<Resultado> resultados, float[] umbrales, double iouAcierto) {
    long objetivos = 0;
    double ms = 0;
    double candidatas = 0;
    for (Resultado r : resultados) {
      objetivos += r.objetivos;
      ms += r.milisegundos;
      candidatas += r.candidatas;
    }
    int n = Math.max(1, resultados.size());
    System.out.printf("%d imágenes, %d caras objetivo, IoU de acierto %.2f; %.0f ms por imagen (un hilo, "
        + "referencia en double), %.0f candidatas por imagen%n", resultados.size(), objetivos, iouAcierto, ms / n,
        candidatas / n);
    System.out.println("  umbral  recall   FP/imagen  duplicados/imagen  precisión");
    for (float u : umbrales) {
      double[] m = resumen(resultados, u);
      System.out.printf("  %.3f   %.4f   %8.3f   %8.3f           %.4f%n", u, m[0], m[1], m[2], m[3]);
    }
    // Mayor recall que se consigue sin pasar de un presupuesto de falsos positivos por imagen.
    List<Float> falsos = new ArrayList<>();
    for (Resultado r : resultados) {
      for (int i = 0; i < r.clases.length; i++) {
        if (r.clases[i] == FALSO || r.clases[i] == DUPLICADO) {
          falsos.add(r.puntuaciones[i]);
        }
      }
    }
    falsos.sort((a, b) -> Float.compare(b, a));
    for (double presupuesto : new double[] {0.2, 0.5, 1, 2, 5}) {
      int permitidos = (int) Math.floor(presupuesto * n);
      // El umbral queda justo por encima del primer falso positivo que ya no cabe.
      float umbral = falsos.size() <= permitidos ? umbrales[0]
          : Math.max(umbrales[0], Math.nextUp((float) falsos.get(permitidos)));
      double[] m = resumen(resultados, umbral);
      System.out.printf("  con ≤ %.1f FP/imagen: umbral %.6f, recall %.4f, FP/imagen %.3f%n", presupuesto, umbral,
          m[0], m[1]);
    }
  }
}
