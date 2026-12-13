package barrido;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import mainserver.config.ClusterConfig;
import mainserver.wire.WireWriter;

/**
 * Barrido de c cámaras (D-31). Dos pasos, porque cada instancia escribe sus métricas en su propia PC:
 *
 * <pre>
 *   java -cp build barrido.Barrido correr --config cluster.properties --url-base http://IP:8081
 *        [--urls archivo] [--puntos 3,6,12,24,48] [--calentamiento 20] [--medicion 60] [--primer-id 1]
 *        [--etiqueta filtro-4w] [--salida data/barrido] [--quitar-al-final]
 *   java -cp build barrido.Barrido resumir --puntos data/barrido/puntos.csv --metricas DIR [--fps 3]
 *        [--primer-id 1] [--caida horaMs]
 * </pre>
 *
 * <p>{@code correr} agrega las cámaras con {@code CAMERA_ADD} hasta llegar a cada c (las URL salen de
 * {@code bench/camara-sim}: {@code --url-base} con puertos consecutivos, o una por línea en {@code --urls} si hay
 * varios emuladores), espera el calentamiento, mide durante la ventana contando las {@code DETECTION} que llegan
 * por {@code EVENT} y anota la ventana en {@code puntos.csv}. Los modos con y sin filtro (D-15) y la cantidad de
 * {@code AIWorker} se fijan al arrancar el clúster; la etiqueta los distingue.
 *
 * <p>{@code resumir} toma los {@code metricas-<id>.csv} y {@code latencias-<id>.csv} recogidos de las instancias
 * (copiados a {@code DIR}) y escribe {@code resumen.csv} junto a {@code puntos.csv}. Con {@code --caida} mide
 * además cuánto tardan las cámaras de una instancia que se mató a esa hora en procesar en otra.
 *
 * <p><b>Hilos:</b> el principal y el de la suscripción a {@code EVENT} de {@link Cluster}.
 */
public final class Barrido {
  private Barrido() {}

  public static void main(String[] args) throws Exception {
    if (args.length == 0 || !(args[0].equals("correr") || args[0].equals("resumir"))) {
      uso();
      System.exit(2);
    }
    Map<String, String> op = opciones(args);
    if (args[0].equals("correr")) correr(op);
    else resumir(op);
  }

  static void uso() {
    System.out.println("""
        uso: barrido.Barrido correr --config cluster.properties (--url-base http://IP:8081 | --urls archivo)
                 [--puntos 3,6,12,24,48] [--calentamiento 20] [--medicion 60] [--primer-id 1]
                 [--etiqueta texto] [--salida data/barrido] [--quitar-al-final]
             barrido.Barrido resumir --puntos data/barrido/puntos.csv --metricas DIR [--fps 3] [--primer-id 1]
                 [--caida horaMs]""");
  }

  static Map<String, String> opciones(String[] args) {
    Map<String, String> m = new HashMap<>();
    for (int i = 1; i < args.length; i++) {
      String k = args[i];
      if (!k.startsWith("--")) fallar("argumento inesperado: " + k);
      if (k.equals("--quitar-al-final")) {
        m.put(k, "sí");
        continue;
      }
      if (i + 1 >= args.length) fallar("falta el valor de " + k);
      m.put(k, args[++i]);
    }
    return m;
  }

  static void fallar(String msg) {
    System.err.println("barrido: " + msg);
    uso();
    System.exit(2);
  }

  static String requerida(Map<String, String> op, String k) {
    String v = op.get(k);
    if (v == null) fallar("falta " + k);
    return v;
  }

  /** URL de las cámaras: {@code --urls} (una por línea) o {@code --url-base} con puertos consecutivos. */
  static List<String> urls(Map<String, String> op, int cuantas) throws IOException {
    List<String> r = new ArrayList<>();
    if (op.containsKey("--urls")) {
      for (String l : Files.readAllLines(Paths.get(op.get("--urls")), StandardCharsets.UTF_8)) {
        if (!l.isBlank() && !l.startsWith("#")) r.add(l.trim());
      }
      if (r.size() < cuantas) fallar("--urls tiene " + r.size() + " URL y el barrido llega a " + cuantas);
      return r;
    }
    URI base = URI.create(requerida(op, "--url-base"));
    if (base.getHost() == null || base.getPort() < 0) fallar("--url-base debe ser como http://IP:8081");
    for (int i = 0; i < cuantas; i++) r.add("http://" + base.getHost() + ":" + (base.getPort() + i) + "/video");
    return r;
  }

  static void correr(Map<String, String> op) throws Exception {
    ClusterConfig cfg = ClusterConfig.load(Paths.get(requerida(op, "--config")));
    List<Integer> puntos = new ArrayList<>();
    for (String p : op.getOrDefault("--puntos", "3,6,12,24,48").split(",")) puntos.add(Integer.parseInt(p.trim()));
    for (int i = 1; i < puntos.size(); i++) {
      if (puntos.get(i) <= puntos.get(i - 1)) fallar("--puntos debe ir de menor a mayor");
    }
    int maxC = puntos.get(puntos.size() - 1);
    long calentamiento = (long) (Double.parseDouble(op.getOrDefault("--calentamiento", "20")) * 1000);
    long medicion = (long) (Double.parseDouble(op.getOrDefault("--medicion", "60")) * 1000);
    int primerId = Integer.parseInt(op.getOrDefault("--primer-id", "1"));
    String etiqueta = op.getOrDefault("--etiqueta", "barrido").replace(',', '_');
    Path salida = Paths.get(op.getOrDefault("--salida", "data/barrido"));
    Files.createDirectories(salida);
    List<String> urls = urls(op, maxC);

    try (Cluster cl = new Cluster(cfg)) {
      Map<Integer, String> existentes = cl.camaras();
      for (int k = 0; k < maxC; k++) {
        String url = existentes.get(primerId + k);
        if (url != null && !url.equals(urls.get(k))) {
          fallar("la cámara " + (primerId + k) + " ya existe con otra URL (" + url + "); usa --primer-id");
        }
      }
      cl.suscribir();
      Path archivo = salida.resolve("puntos.csv");
      boolean nuevo = !Files.exists(archivo);
      try (BufferedWriter w = Files.newBufferedWriter(archivo, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
          StandardOpenOption.APPEND)) {
        if (nuevo) w.write("etiqueta,c,inicioMs,finMs,detecciones,deteccionesPorS\n");
        int puestas = 0;
        for (int c : puntos) {
          for (; puestas < c; puestas++) {
            int id = primerId + puestas;
            if (existentes.containsKey(id)) continue;
            cl.proponer(Cluster.CAMERA_ADD, new WireWriter().u16(id).str(urls.get(puestas)).str("sim-" + id).toBytes());
          }
          System.out.printf(Locale.ROOT, "barrido: c = %d cámaras registradas; calentamiento de %.0f s%n", c,
              calentamiento / 1000.0);
          Thread.sleep(calentamiento);
          cl.sacarEventos();
          long inicio = System.currentTimeMillis();
          Thread.sleep(medicion);
          long fin = System.currentTimeMillis();
          long detecciones = cl.sacarEventos().stream()
              .filter(e -> e.tipo() == Cluster.DETECTION && e.horaMs() > inicio && e.horaMs() <= fin).count();
          double porS = detecciones / ((fin - inicio) / 1000.0);
          w.write(String.format(Locale.ROOT, "%s,%d,%d,%d,%d,%.3f%n", etiqueta, c, inicio, fin, detecciones, porS));
          w.flush();
          System.out.printf(Locale.ROOT, "barrido: c = %d medido de %d a %d: %d DETECTION (%.2f/s)%n", c, inicio, fin,
              detecciones, porS);
        }
      }
      if (op.containsKey("--quitar-al-final")) {
        for (int k = 0; k < maxC; k++) {
          int id = primerId + k;
          if (!existentes.containsKey(id)) cl.proponer(Cluster.CAMERA_REMOVE, new WireWriter().u16(id).toBytes());
        }
        System.out.println("barrido: cámaras del barrido quitadas");
      }
    }
    System.out.println("barrido: ventanas en " + salida.resolve("puntos.csv")
        + "; recoge metricas-*.csv y latencias-*.csv de cada instancia y corre «resumir»");
  }

  static void resumir(Map<String, String> op) throws Exception {
    Path puntosCsv = Paths.get(requerida(op, "--puntos"));
    Path dir = Paths.get(requerida(op, "--metricas"));
    double fps = Double.parseDouble(op.getOrDefault("--fps", "3").replace(',', '.'));
    int primerId = Integer.parseInt(op.getOrDefault("--primer-id", "1"));
    List<Resumen.Punto> puntos = Resumen.leerPuntos(puntosCsv);
    List<Resumen.Fila> filas = Resumen.leerMetricas(dir);
    List<Resumen.Latencia> lats = Resumen.leerLatencias(dir);
    if (filas.isEmpty()) fallar("no hay metricas-*.csv en " + dir);
    StringBuilder csv = new StringBuilder(Resumen.CABECERA).append('\n');
    String saturacion = null;
    System.out.printf("%-12s %4s %8s %8s %6s %8s %8s %8s  %s%n", "etiqueta", "c", "fps/cám", "mín", "desc.", "p50 ms",
        "p99 ms", "det/s", "saturado");
    for (Resumen.Punto p : puntos) {
      Resumen.Resultado r = Resumen.calcular(p, fps, primerId, filas, lats);
      csv.append(Resumen.fila(r, fps)).append('\n');
      System.out.printf(Locale.ROOT, "%-12s %4d %8.2f %8.2f %6d %8d %8d %8.2f  %s%n", p.etiqueta(), p.c(), r.fpsMedio(),
          r.fpsMin(), r.descartados(), r.p50(), r.p99(), r.deteccionesPorS(), r.saturado());
      if (saturacion == null && !r.saturado().equals("no")) saturacion = p.etiqueta() + " c = " + p.c();
    }
    Path salida = puntosCsv.resolveSibling("resumen.csv");
    Files.writeString(salida, csv.toString(), StandardCharsets.UTF_8);
    System.out.println("punto de saturación: " + (saturacion == null ? "no se alcanzó" : saturacion));
    System.out.println("resumen en " + salida);
    if (op.containsKey("--caida")) {
      Map<Integer, Long> t = Resumen.reasignacion(filas, Long.parseLong(op.get("--caida")));
      if (t.isEmpty()) {
        System.out.println("caída: ninguna cámara pasó a otra instancia después de esa hora");
      } else {
        t.forEach((cam, ms) -> System.out.printf("caída: cámara %d procesa en otra instancia a los %d ms%n", cam, ms));
        System.out.println("caída: máximo " + t.values().stream().mapToLong(Long::longValue).max().getAsLong()
            + " ms (resolución: metricas.ms)");
      }
    }
  }
}
