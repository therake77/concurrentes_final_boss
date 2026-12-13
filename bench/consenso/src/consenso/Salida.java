package consenso;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Una fila de resultados por corrida: CSV (se agrega al final del archivo; el encabezado se escribe una vez) y
 * resumen legible. Los valores no medidos van como {@code n/d}; la proyección solo existe en las corridas
 * cortadas por tiempo y es siempre una estimación.
 *
 * <p>Una corrida = un algoritmo, una red y una carga. D-18: nunca se mezclan redes en una tabla; la columna
 * {@code red} permite filtrar.
 *
 * <p>{@link #agregar} es {@code synchronized} (un solo proceso escribe a la vez); no hay más estado.
 */
public final class Salida {
    private Salida() {}

    /** Columnas, en orden. Las primeras son las de D-20; las siguientes, apoyo para leer y comparar. */
    public static final List<String> COLUMNAS = List.of("algoritmo", "red", "carga", "conexiones", "ventana",
            "confirmadas", "segundos", "cortada", "throughput_cps", "proyeccion_estimada_s", "p50_ms", "p99_ms",
            "msgs_por_commit", "bytes_por_commit", "cpu_pct", "ram_mb", "verificador", "rechazadas", "reintentos",
            "reconexiones", "recuperacion_ms", "silencio_max_ms", "bytes_entrada", "nodos", "fecha");

    public static final String ND = "n/d";

    /** Fila ordenada; toda columna no puesta queda en {@code n/d}. */
    public static final class Fila {
        private final Map<String, String> v = new LinkedHashMap<>();

        public Fila() {
            for (String c : COLUMNAS) v.put(c, ND);
        }

        public Fila set(String columna, String valor) {
            if (!v.containsKey(columna)) throw new IllegalArgumentException("columna desconocida: " + columna);
            v.put(columna, valor);
            return this;
        }

        public String get(String columna) {
            return v.get(columna);
        }
    }

    public static String encabezado() {
        return String.join(",", COLUMNAS);
    }

    public static String linea(Fila f) {
        StringBuilder b = new StringBuilder();
        for (String c : COLUMNAS) {
            if (b.length() > 0) b.append(',');
            b.append(csv(f.get(c)));
        }
        return b.toString();
    }

    static String csv(String s) {
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    /** Agrega la fila al CSV, creando el archivo (y su carpeta) con el encabezado si no existe o está vacío. */
    public static synchronized void agregar(Path archivo, Fila f) throws IOException {
        Path dir = archivo.toAbsolutePath().getParent();
        if (dir != null) Files.createDirectories(dir);
        boolean nuevo = !Files.exists(archivo) || Files.size(archivo) == 0;
        StringBuilder b = new StringBuilder();
        if (nuevo) b.append(encabezado()).append('\n');
        b.append(linea(f)).append('\n');
        Files.write(archivo, b.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    /** Agrega texto al resumen acumulado (mismo criterio que {@link #agregar}). */
    public static synchronized void agregarTexto(Path archivo, String texto) throws IOException {
        Path dir = archivo.toAbsolutePath().getParent();
        if (dir != null) Files.createDirectories(dir);
        Files.write(archivo, texto.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    /** Resumen de una fila para leer en la terminal y para el informe. */
    public static String resumen(Fila f) {
        StringBuilder b = new StringBuilder();
        b.append("== ").append(f.get("algoritmo")).append(" | red ").append(f.get("red")).append(" | carga ")
                .append(f.get("carga")).append(" | ").append(f.get("conexiones")).append(" conexiones × ventana ")
                .append(f.get("ventana")).append(" | ").append(f.get("fecha")).append(" ==\n");
        boolean cortada = !f.get("cortada").equals("no");
        b.append("  confirmadas      ").append(f.get("confirmadas")).append(" de ").append(f.get("carga"))
                .append(" en ").append(f.get("segundos")).append(" s");
        b.append(cortada ? "  (CORTADA: " + f.get("cortada") + ")" : "  (completa)").append('\n');
        b.append("  throughput       ").append(f.get("throughput_cps")).append(" commits/s")
                .append(cortada ? " (parcial: confirmadas ÷ tiempo transcurrido)" : "").append('\n');
        if (cortada) {
            b.append("  proyección       ").append(f.get("proyeccion_estimada_s"))
                    .append(" s para la carga completa: ESTIMADA (carga ÷ throughput parcial), no medida\n");
        }
        b.append("  latencia         p50 ").append(f.get("p50_ms")).append(" ms, p99 ").append(f.get("p99_ms"))
                .append(" ms (SUBMIT → SUBMIT_OK)\n");
        b.append("  por commit       ").append(f.get("msgs_por_commit")).append(" tramas nodo↔nodo enviadas, ")
                .append(f.get("bytes_por_commit")).append(" bytes\n");
        b.append("  recursos         ");
        if (f.get("cpu_pct").equals(ND)) {
            b.append("n/d (instancias no locales o PIDs no dados)\n");
        } else {
            b.append("CPU ").append(f.get("cpu_pct")).append(" % de un núcleo (suma de nodos), RAM ")
                    .append(f.get("ram_mb")).append(" MB (suma de picos)\n");
        }
        b.append("  verificador      ").append(f.get("verificador")).append('\n');
        if (!f.get("recuperacion_ms").equals(ND)) {
            b.append("  recuperación     ").append(f.get("recuperacion_ms")).append(" ms desde la falla hasta el primer commit")
                    .append('\n');
        }
        b.append("  silencio máximo  ").append(f.get("silencio_max_ms")).append(" ms entre dos commits seguidos\n");
        b.append("  rechazadas ").append(f.get("rechazadas")).append(", reintentos ").append(f.get("reintentos"))
                .append(", reconexiones ").append(f.get("reconexiones")).append('\n');
        return b.toString();
    }

    /** Para las pruebas: columnas de una línea CSV simple (sin comillas). */
    static List<String> partir(String linea) {
        return Arrays.asList(linea.split(",", -1));
    }
}
