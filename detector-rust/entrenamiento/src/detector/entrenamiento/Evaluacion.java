package detector.entrenamiento;

import detector.referencia.ModeloDetector;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Utilidades de evaluación compartidas. */
public final class Evaluacion {
  private Evaluacion() {
  }

  /**
   * Diferencia de logits de cada muestra con el archivo tal como lo ejecuta la referencia. Cada hilo escribe
   * solo su tramo del resultado; el modelo es inmutable, así que no hay candados.
   */
  public static double[] diferenciasDelArchivo(byte[] cubw, Cubs conjunto, int hilos) {
    ModeloDetector modelo = ModeloDetector.cargar(cubw);
    if (conjunto.alto != modelo.ventanaAlto || conjunto.ancho != modelo.ventanaAncho) {
      throw new IllegalArgumentException("las muestras no tienen el tamaño de la ventana del modelo");
    }
    double[] r = new double[conjunto.n];
    ExecutorService pool = Executors.newFixedThreadPool(hilos);
    try {
      List<Callable<Void>> tareas = new ArrayList<>();
      for (int t = 0; t < hilos; t++) {
        final int a = (int) ((long) t * conjunto.n / hilos);
        final int b = (int) ((long) (t + 1) * conjunto.n / hilos);
        tareas.add(() -> {
          double[] x = new double[conjunto.alto * conjunto.ancho];
          for (int i = a; i < b; i++) {
            byte[] m = conjunto.muestra(i);
            for (int k = 0; k < x.length; k++) {
              x[k] = (m[k] & 0xFF) / 255.0;
            }
            ModeloDetector.Mapa salida = modelo.evaluar(x, conjunto.alto, conjunto.ancho);
            r[i] = salida.v[1] - salida.v[0];
          }
          return null;
        });
      }
      for (Future<Void> f : pool.invokeAll(tareas)) {
        f.get();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } catch (ExecutionException e) {
      throw new IllegalStateException(e.getCause());
    } finally {
      pool.shutdownNow();
    }
    return r;
  }
}
