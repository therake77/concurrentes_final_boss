package barrido;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Cruza las ventanas de medición del barrido ({@code puntos.csv}) con lo que escribió cada instancia
 * ({@code metricas-<id>.csv} y {@code latencias-<id>.csv} de {@code mainserver-java}) y calcula las métricas de
 * D-31 por punto. Sin hilos ni estado compartido.
 *
 * <ul>
 *   <li>Frames procesados por segundo por cámara: incremento del contador {@code procesados} dentro de la
 *       ventana, sumando las instancias por las que pasó la cámara. Si un contador baja (la cámara volvió a una
 *       instancia), se cuenta desde 0.
 *   <li>Latencia frame → commit: p50 y p99 exactos de las muestras con hora de commit dentro de la ventana.
 *   <li>Saturación: el fps medio por cámara cae debajo del 90 % del muestreo objetivo, o la p99 pasa de 2 s.
 *   <li>CPU: media de {@code cpuProceso} (fracción de toda la PC) por instancia; RAM: máximo de {@code heapMB}.
 * </ul>
 */
final class Resumen {
  private Resumen() {}

  record Punto(String etiqueta, int c, long inicioMs, long finMs, long detecciones) {}

  record Fila(long horaMs, int instancia, int camara, long leidos, long procesados, long descartados,
      long confirmadas, double cpu, long heapMB) {}

  record Latencia(long horaMs, int instancia, int camara, long ms) {}

  record Resultado(Punto punto, int camarasConDatos, double fpsMedio, double fpsMin, long descartados,
      long muestrasLat, long p50, long p99, double deteccionesPorS, long confirmadasCsv, Map<Integer, Double> cpu,
      Map<Integer, Long> heap, String saturado) {}

  static List<Punto> leerPuntos(Path archivo) throws IOException {
    List<Punto> r = new ArrayList<>();
    for (String l : Files.readAllLines(archivo, StandardCharsets.UTF_8)) {
      if (l.isBlank() || l.startsWith("etiqueta")) continue;
      String[] p = l.split(",");
      r.add(new Punto(p[0], Integer.parseInt(p[1]), Long.parseLong(p[2]), Long.parseLong(p[3]), Long.parseLong(p[4])));
    }
    return r;
  }

  /** Lee todos los {@code metricas-*.csv} bajo {@code dir} (recursivo). */
  static List<Fila> leerMetricas(Path dir) throws IOException {
    List<Fila> r = new ArrayList<>();
    for (Path f : archivos(dir, "metricas-")) {
      Map<String, Integer> col = null;
      for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
        if (l.isBlank()) continue;
        String[] p = l.split(",");
        if (l.startsWith("horaMs")) {
          col = new HashMap<>();
          for (int i = 0; i < p.length; i++) col.put(p[i], i);
          continue;
        }
        if (col == null) throw new IOException(f + ": falta la cabecera");
        r.add(new Fila(Long.parseLong(p[col.get("horaMs")]), Integer.parseInt(p[col.get("instancia")]),
            Integer.parseInt(p[col.get("camara")]), Long.parseLong(p[col.get("leidos")]),
            Long.parseLong(p[col.get("procesados")]), Long.parseLong(p[col.get("descartadosCola")]),
            Long.parseLong(p[col.get("confirmadas")]), Double.parseDouble(p[col.get("cpuProceso")]),
            Long.parseLong(p[col.get("heapMB")])));
      }
    }
    return r;
  }

  static List<Latencia> leerLatencias(Path dir) throws IOException {
    List<Latencia> r = new ArrayList<>();
    for (Path f : archivos(dir, "latencias-")) {
      for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
        if (l.isBlank() || l.startsWith("horaCommitMs")) continue;
        String[] p = l.split(",");
        r.add(new Latencia(Long.parseLong(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Long.parseLong(p[3])));
      }
    }
    return r;
  }

  private static List<Path> archivos(Path dir, String prefijo) throws IOException {
    try (Stream<Path> s = Files.walk(dir)) {
      return s.filter(p -> {
        String n = p.getFileName().toString();
        return n.startsWith(prefijo) && n.endsWith(".csv");
      }).sorted().toList();
    }
  }

  /** Incremento de un contador acumulado en (a, b], con su última fila ≤ a como base (0 si no hay). */
  static long incremento(List<Fila> serie, long a, long b, java.util.function.ToLongFunction<Fila> campo) {
    long previo = 0;
    long suma = 0;
    for (Fila f : serie) {
      if (f.horaMs() <= a) {
        previo = campo.applyAsLong(f);
        continue;
      }
      if (f.horaMs() > b) break;
      long v = campo.applyAsLong(f);
      suma += v >= previo ? v - previo : v; // bajó: la cámara volvió a la instancia y el contador empezó de 0
      previo = v;
    }
    return suma;
  }

  static long percentil(long[] ordenado, double p) {
    if (ordenado.length == 0) return -1;
    return ordenado[(int) Math.min(ordenado.length - 1, Math.round(p * (ordenado.length - 1)))];
  }

  static Resultado calcular(Punto pt, double fpsObjetivo, int primerId, List<Fila> filas, List<Latencia> lats) {
    long a = pt.inicioMs(), b = pt.finMs();
    double seg = (b - a) / 1000.0;
    Map<String, List<Fila>> series = new TreeMap<>();
    for (Fila f : filas) series.computeIfAbsent(f.instancia() + "/" + f.camara(), k -> new ArrayList<>()).add(f);
    for (List<Fila> s : series.values()) s.sort((x, y) -> Long.compare(x.horaMs(), y.horaMs()));
    Map<Integer, Long> procesados = new TreeMap<>();
    long descartados = 0, confirmadas = 0;
    for (List<Fila> s : series.values()) {
      int cam = s.get(0).camara();
      if (cam < primerId || cam >= primerId + pt.c()) continue;
      procesados.merge(cam, incremento(s, a, b, Fila::procesados), Long::sum);
      descartados += incremento(s, a, b, Fila::descartados);
      confirmadas += incremento(s, a, b, Fila::confirmadas);
    }
    double suma = 0, min = Double.MAX_VALUE;
    int conDatos = 0;
    for (int cam = primerId; cam < primerId + pt.c(); cam++) {
      long p = procesados.getOrDefault(cam, 0L);
      if (p > 0) conDatos++;
      double fps = p / seg;
      suma += fps;
      min = Math.min(min, fps);
    }
    double medio = suma / pt.c();
    long[] ms = lats.stream().filter(l -> l.horaMs() > a && l.horaMs() <= b
        && l.camara() >= primerId && l.camara() < primerId + pt.c()).mapToLong(Latencia::ms).toArray();
    Arrays.sort(ms);
    long p50 = percentil(ms, 0.5), p99 = percentil(ms, 0.99);
    // CPU: una muestra por (instancia, hora), aunque haya una fila por cámara.
    Map<Integer, Map<Long, Double>> cpuPorHora = new TreeMap<>();
    Map<Integer, Long> heap = new TreeMap<>();
    for (Fila f : filas) {
      if (f.horaMs() <= a || f.horaMs() > b) continue;
      if (f.cpu() >= 0) cpuPorHora.computeIfAbsent(f.instancia(), k -> new HashMap<>()).put(f.horaMs(), f.cpu());
      heap.merge(f.instancia(), f.heapMB(), Math::max);
    }
    Map<Integer, Double> cpu = new TreeMap<>();
    cpuPorHora.forEach((i, m) -> cpu.put(i, m.values().stream().mapToDouble(Double::doubleValue).average().orElse(-1)));
    List<String> motivos = new ArrayList<>();
    if (medio < 0.9 * fpsObjetivo) {
      motivos.add(String.format(Locale.ROOT, "fps %.2f < 90%% de %.1f", medio, fpsObjetivo));
    }
    if (p99 > 2000) motivos.add("p99 " + p99 + " ms > 2 s");
    return new Resultado(pt, conDatos, medio, min == Double.MAX_VALUE ? 0 : min, descartados, ms.length, p50, p99,
        pt.detecciones() / seg, confirmadas, cpu, heap, motivos.isEmpty() ? "no" : "sí: " + String.join("; ", motivos));
  }

  static final String CABECERA = "etiqueta,c,duracionS,camarasConDatos,fpsObjetivo,fpsMedioPorCamara,fpsMinPorCamara,"
      + "descartadosCola,latP50ms,latP99ms,muestrasLatencia,deteccionesPorS,confirmadasCsv,cpuPorInstancia,"
      + "heapMaxMBPorInstancia,saturado";

  static String fila(Resultado r, double fpsObjetivo) {
    StringBuilder cpu = new StringBuilder(), heap = new StringBuilder();
    r.cpu().forEach((i, v) -> cpu.append(cpu.length() == 0 ? "" : " ").append(i).append(':')
        .append(String.format(Locale.ROOT, "%.0f%%", v * 100)));
    r.heap().forEach((i, v) -> heap.append(heap.length() == 0 ? "" : " ").append(i).append(':').append(v));
    return String.format(Locale.ROOT, "%s,%d,%.1f,%d,%.1f,%.2f,%.2f,%d,%d,%d,%d,%.2f,%d,%s,%s,%s",
        r.punto().etiqueta(), r.punto().c(), (r.punto().finMs() - r.punto().inicioMs()) / 1000.0, r.camarasConDatos(),
        fpsObjetivo, r.fpsMedio(), r.fpsMin(), r.descartados(), r.p50(), r.p99(), r.muestrasLat(), r.deteccionesPorS(),
        r.confirmadasCsv(), cpu, heap, r.saturado().replace(',', ';'));
  }

  /**
   * Fallas a escala (D-31): para cada cámara que, después de {@code caidaMs}, procesa frames en otra instancia
   * distinta de la que la tenía, el tiempo hasta la primera fila de la nueva instancia con frames procesados. La
   * resolución es la de {@code metricas.ms}.
   */
  static Map<Integer, Long> reasignacion(List<Fila> filas, long caidaMs) {
    Map<Integer, Integer> antes = new TreeMap<>();
    Map<Integer, Long> horaAntes = new HashMap<>();
    for (Fila f : filas) {
      if (f.horaMs() <= caidaMs && f.horaMs() >= horaAntes.getOrDefault(f.camara(), Long.MIN_VALUE)) {
        antes.put(f.camara(), f.instancia());
        horaAntes.put(f.camara(), f.horaMs());
      }
    }
    Map<Integer, Long> r = new TreeMap<>();
    List<Fila> orden = new ArrayList<>(filas);
    orden.sort((x, y) -> Long.compare(x.horaMs(), y.horaMs()));
    for (Fila f : orden) {
      Integer prev = antes.get(f.camara());
      if (f.horaMs() > caidaMs && prev != null && f.instancia() != prev && f.procesados() > 0
          && !r.containsKey(f.camara())) {
        r.put(f.camara(), f.horaMs() - caidaMs);
      }
    }
    return r;
  }
}
