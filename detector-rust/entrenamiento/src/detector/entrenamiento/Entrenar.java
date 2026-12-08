package detector.entrenamiento;

import detector.referencia.Cubw;
import detector.referencia.ModeloDetector;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Entrena el detector y exporta CUBW v2.
 *
 * <pre>
 * Entrenar --entrenamiento a.cubs[,b.cubs] --validacion v.cubs --salida carpeta
 *          [--mineria negativos.cubs[,...]] [--modelo detector.cubw]
 *          [--arquitectura c16k3,p2,c32k4,p2,f,l64,l2] [--epocas 30] [--lote 128] [--tasa 0.02]
 *          [--momento 0.9] [--decaimiento 0.0005] [--hilos 8] [--fragmentos 8] [--semilla 1]
 *          [--negativos-por-positivo 3] [--peso-cara 1] [--desplazamiento 2] [--brillo 0.15] [--zoom 0]
 *          [--sin-aumentos] [--temperatura 1|auto] [--reanudar ultimo.ckpt] [--hasta N]
 *          [--cara-min 40] [--factor 1.25] [--nms 0.3]
 * </pre>
 *
 * En la carpeta de salida quedan {@code ultimo.ckpt} (para reanudar), {@code mejor.cubw} (mayor AUC de
 * validación), {@code entrenamiento.csv} y el modelo final.
 */
public final class Entrenar {
  private Entrenar() {
  }

  private static Cubs cargar(String rutas) throws IOException {
    List<Cubs> partes = new ArrayList<>();
    for (String r : rutas.split(",")) {
      Cubs c = Cubs.leer(Paths.get(r.trim()));
      System.out.printf("%s: %d muestras, %d positivos%n", r.trim(), c.n, c.positivos());
      partes.add(c);
    }
    return partes.size() == 1 ? partes.get(0) : Cubs.juntar(partes);
  }

  /** Tasa con calentamiento de una época y caída en coseno hasta el 2 %. */
  static double tasa(double base, int epoca, int epocas) {
    if (epoca == 1 && epocas > 3) {
      return base * 0.5;
    }
    double avance = epocas <= 1 ? 0 : (epoca - 1) / (double) (epocas - 1);
    return base * (0.02 + 0.98 * 0.5 * (1 + Math.cos(Math.PI * avance)));
  }

  public static void main(String[] args) throws IOException {
    Opciones o = new Opciones(args);
    String rutasEntrenamiento = o.obligatorio("entrenamiento");
    String rutasMineria = o.texto("mineria", "");
    Path rutaValidacion = o.ruta("validacion");
    Path salida = o.ruta("salida");
    Path rutaModelo = Paths.get(o.texto("modelo", salida.resolve("detector.cubw").toString()));
    Entrenador.Config c = new Entrenador.Config();
    c.arquitectura = o.texto("arquitectura", c.arquitectura);
    c.lote = o.entero("lote", c.lote);
    c.momento = o.decimal("momento", c.momento);
    c.decaimiento = o.decimal("decaimiento", c.decaimiento);
    c.hilos = o.entero("hilos", Math.min(8, Runtime.getRuntime().availableProcessors()));
    c.fragmentos = o.entero("fragmentos", c.fragmentos);
    c.semilla = o.entero("semilla", 1);
    c.pesoCara = o.decimal("peso-cara", c.pesoCara);
    c.negativosPorPositivo = o.decimal("negativos-por-positivo", c.negativosPorPositivo);
    c.aumentos = !o.tiene("sin-aumentos");
    c.desplazamiento = o.entero("desplazamiento", c.desplazamiento);
    c.brillo = o.decimal("brillo", c.brillo);
    c.zoom = o.decimal("zoom", c.zoom);
    int epocas = o.entero("epocas", 30);
    int hasta = o.entero("hasta", epocas);
    double tasaBase = o.decimal("tasa", 0.02);
    String temperatura = o.texto("temperatura", "1");
    String reanudar = o.texto("reanudar", "");
    float caraMin = (float) o.decimal("cara-min", 40);
    float factor = (float) o.decimal("factor", 1.25);
    float nms = (float) o.decimal("nms", 0.3);
    o.comprobar();

    Files.createDirectories(salida);
    Cubs base = cargar(rutasEntrenamiento);
    Cubs mineria = rutasMineria.isEmpty() ? null : cargar(rutasMineria);
    if (mineria != null && mineria.positivos() != 0) {
      throw new IllegalArgumentException("--mineria solo admite negativos");
    }
    Cubs validacion = cargar(rutaValidacion.toString());

    try (Entrenador e = new Entrenador(c, base, mineria)) {
      int primera = 1;
      double mejor = -1;
      if (!reanudar.isEmpty()) {
        double[] r = e.reanudar(Paths.get(reanudar));
        primera = (int) r[0] + 1;
        mejor = r[1];
        System.out.println("reanudando desde la época " + primera);
      }
      long parametros = e.parametros().stream().mapToLong(m -> m.data.length).sum();
      System.out.printf("red %s (%d parámetros), lote %d, tasa %.4f, %d hilos, %d fragmentos, semilla %d%n",
          c.arquitectura, parametros, c.lote, tasaBase, c.hilos, c.fragmentos, c.semilla);
      Path csv = salida.resolve("entrenamiento.csv");
      boolean nuevo = reanudar.isEmpty() || !Files.exists(csv);
      long inicio = System.nanoTime();
      try (PrintWriter log = new PrintWriter(Files.newBufferedWriter(csv, StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          nuevo ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND))) {
        if (nuevo) {
          log.println("epoca,tasa,muestras,perdida,exactitud,val_perdida,val_auc,val_precision,val_recall,segundos");
        }
        for (int epoca = primera; epoca <= Math.min(hasta, epocas); epoca++) {
          double lr = tasa(tasaBase, epoca, epocas);
          Entrenador.Estadistica s = e.epoca(epoca, lr);
          double[] d = e.diferencias(validacion);
          double auc = Metricas.auc(d, validacion.etiquetas);
          double perdida = Metricas.perdida(d, validacion.etiquetas, 1);
          double[] m = Metricas.enUmbral(d, validacion.etiquetas, 0.5f);
          System.out.printf("época %2d/%d  tasa %.5f  pérdida %.4f  exactitud %.4f | val pérdida %.4f AUC %.5f "
              + "precisión %.4f recall %.4f | %d muestras en %.1f s (%.0f muestras/s)%n", epoca, epocas, lr,
              s.perdida, s.exactitud, perdida, auc, m[0], m[1], s.muestras, s.segundos, s.muestras / s.segundos);
          System.out.flush();
          log.printf(java.util.Locale.ROOT, "%d,%.6f,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.2f%n", epoca, lr, s.muestras,
              s.perdida, s.exactitud, perdida, auc, m[0], m[1], s.segundos);
          log.flush();
          if (auc > mejor) {
            mejor = auc;
            Files.write(salida.resolve("mejor.cubw"), e.exportar(caraMin, factor, nms, 1).escribir());
          }
          e.guardar(salida.resolve("ultimo.ckpt"), epoca, mejor);
        }
      }
      System.out.printf("entrenamiento: %.0f s%n", (System.nanoTime() - inicio) / 1e9);

      double[] d = e.diferencias(validacion);
      double t = temperatura.equals("auto") ? Metricas.temperatura(d, validacion.etiquetas)
          : Double.parseDouble(temperatura);
      Cubw modelo = e.exportar(caraMin, factor, nms, t);
      byte[] bytes = modelo.escribir();
      ModeloDetector.cargar(bytes); // el archivo debe pasar las reglas del detector
      Files.write(rutaModelo, bytes);
      for (int i = 0; i < d.length; i++) {
        d[i] /= t;
      }
      System.out.printf("modelo %s (%d bytes), temperatura %.3f, puntuaciones saturadas en 1,0: %.2f %%%n",
          rutaModelo, bytes.length, t, 100 * Metricas.saturadas(d));
      // Se mide el archivo tal como lo cargará el detector (f32 y media absorbida).
      double[] archivo = Evaluacion.diferenciasDelArchivo(bytes, validacion, c.hilos);
      System.out.printf("validación con el archivo exportado: AUC %.5f, pérdida %.4f%n",
          Metricas.auc(archivo, validacion.etiquetas), Metricas.perdida(archivo, validacion.etiquetas, 1));
      System.out.print(Metricas.tabla(archivo, validacion.etiquetas));
    }
  }
}
