package detector.entrenamiento;

import detector.referencia.Caja;
import detector.referencia.DetectorReferencia;
import detector.referencia.Gris;
import detector.referencia.Imagenes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Una ronda de minería de falsos positivos (D-33): corre el detector de referencia sobre imágenes anotadas y
 * guarda como negativos las detecciones con IoU menor que {@code --iou} con toda cara anotada. Se guarda la
 * ventana exacta que vio la red.
 *
 * <pre>
 * Minar --modelo m.cubw --anotaciones gt.txt --imagenes carpeta --salida negativos.cubs
 *       [--particion j.json (--parte entrenamiento | --excluir validacion)]
 *       [--umbral 0.5] [--iou 0.3] [--maximo 40000] [--por-imagen 12] [--max-imagenes 6000]
 *       [--hilos 8] [--semilla 1]
 * </pre>
 *
 * <p>Hilos: cada uno procesa imágenes enteras con el mismo detector (inmutable); el hilo principal recoge los
 * resultados en el orden de la lista, así la salida no depende de cuántos hilos haya. No hay candados.
 */
public final class Minar {
  private Minar() {
  }

  /** Falsos positivos de una imagen: sus ventanas, de la puntuación más alta a la más baja. */
  static List<byte[]> deImagen(DetectorReferencia d, Gris frame, List<Wider.Cara> caras, float umbral, double iouMax,
      int porImagen) {
    List<Caja> detecciones = DetectorReferencia.nms(d.candidatas(frame, umbral), d.modelo.nmsIoU,
        Integer.MAX_VALUE, null);
    List<byte[]> r = new ArrayList<>();
    Map<Long, double[]> reducidas = new HashMap<>(); // por tamaño de escala
    for (Caja det : detecciones) {
      if (r.size() >= porImagen) {
        break;
      }
      boolean tocaCara = false;
      for (Wider.Cara cara : caras) {
        if (cara.ancho > 0 && cara.alto > 0 && Caja.iou(det, cara.caja()) >= iouMax) {
          tocaCara = true;
          break;
        }
      }
      if (!tocaCara) {
        double[] reducida = reducidas.computeIfAbsent((long) det.rw << 32 | det.rh,
            escala -> Imagenes.reducir(frame, det.rw, det.rh));
        r.add(d.ventanaVista(reducida, det));
      }
    }
    return r;
  }

  public static void main(String[] args) throws IOException, InterruptedException, ExecutionException {
    Opciones o = new Opciones(args);
    Path rutaModelo = o.ruta("modelo");
    Path gt = o.ruta("anotaciones");
    Path carpeta = o.ruta("imagenes");
    Path salida = o.ruta("salida");
    float umbral = (float) o.decimal("umbral", 0.5);
    double iouMax = o.decimal("iou", 0.3);
    int maximo = o.entero("maximo", 40000);
    int porImagen = o.entero("por-imagen", 12);
    int maxImagenes = o.entero("max-imagenes", 6000);
    int hilos = o.entero("hilos", Math.min(8, Runtime.getRuntime().availableProcessors()));
    long semilla = o.entero("semilla", 1);
    Map<String, List<Wider.Cara>> anotaciones = Wider.anotaciones(gt);
    List<String> imagenes = Wider.elegir(o, anotaciones, semilla);
    o.comprobar();

    DetectorReferencia d = DetectorReferencia.cargar(Files.readAllBytes(rutaModelo));
    int total = Math.min(maxImagenes, imagenes.size());
    System.out.printf("minería: %d imágenes como máximo, %d negativos como máximo, %d hilos%n", total, maximo, hilos);
    List<byte[]> negativos = new ArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(hilos);
    long inicio = System.nanoTime();
    int usadas = 0;
    try {
      Deque<Future<List<byte[]>>> pendientes = new ArrayDeque<>();
      int siguiente = 0;
      while (negativos.size() < maximo && usadas < total) {
        while (siguiente < total && pendientes.size() < 2 * hilos) {
          String nombre = imagenes.get(siguiente++);
          pendientes.add(pool.submit(() -> {
            Gris frame = Gris.leer(carpeta.resolve(nombre).toFile());
            return deImagen(d, frame, anotaciones.getOrDefault(nombre, new ArrayList<>()), umbral, iouMax, porImagen);
          }));
        }
        for (byte[] v : pendientes.remove().get()) {
          if (negativos.size() < maximo) {
            negativos.add(v);
          }
        }
        usadas++;
        if (usadas % 250 == 0) {
          System.out.printf("  %d imágenes, %d negativos (%.0f s)%n", usadas, negativos.size(),
              (System.nanoTime() - inicio) / 1e9);
          System.out.flush();
        }
      }
    } finally {
      pool.shutdownNow();
    }
    List<Integer> etiquetas = new ArrayList<>();
    for (int i = 0; i < negativos.size(); i++) {
      etiquetas.add(0);
    }
    Cubs.de(d.modelo.ventanaAlto, d.modelo.ventanaAncho, negativos, etiquetas).escribir(salida);
    System.out.printf("minería: %d negativos de %d imágenes en %.0f s -> %s%n", negativos.size(), usadas,
        (System.nanoTime() - inicio) / 1e9, salida);
  }
}
