package consenso;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * CPU y RAM de los procesos de las instancias cuando son locales (D-20). Con instancias remotas no se mide: las
 * columnas quedan en {@code n/d}.
 *
 * <p>Qué se mide:
 * <ul>
 *   <li><b>CPU</b>: tiempo de CPU acumulado del proceso ({@code ProcessHandle.Info.totalCpuDuration}, en Linux y
 *       Windows). {@code cpuPct} = suma sobre los procesos de (CPU al final − CPU al inicio) ÷ tiempo transcurrido
 *       × 100. Es porcentaje de UN núcleo sumado entre procesos: 100 % = un núcleo entero; un proceso con 4 hilos
 *       a tope da 400 %. Un proceso que murió a mitad de la corrida aporta lo último que se le vio.</li>
 *   <li><b>RAM</b>: memoria residente. Linux: {@code VmRSS} de {@code /proc/<pid>/status}. Windows: "Mem Usage"
 *       (conjunto de trabajo) de {@code tasklist}, que viene de la biblioteca del sistema. {@code ramMb} = suma sobre los
 *       procesos del pico visto en el muestreo (cada {@code intervalo}); un pico más corto que el intervalo
 *       puede pasar sin verse.</li>
 * </ul>
 * No distingue lo que es del algoritmo de lo que es de la JVM: la JVM reserva memoria por su cuenta.
 *
 * <p><b>Hilos:</b> uno propio, {@code recursos-muestreo}, demonio, que escribe en {@link #cpuInicial} y en
 * {@link #cpuFinal}/{@link #ramPico} bajo el monitor de {@code this}. {@link #detener} lo une antes de leer.
 */
public final class Recursos {
    private final Map<Integer, Long> pids = new LinkedHashMap<>();
    private final long intervaloMs;
    private final Map<Integer, Duration> cpuInicial = new HashMap<>();
    private final Map<Integer, Duration> cpuFinal = new HashMap<>();
    private final Map<Integer, Long> ramPico = new HashMap<>();
    private Thread hilo;
    private volatile boolean activo;
    private long inicioNs;
    private long finNs;

    public Recursos(Map<Integer, Long> pids, long intervaloMs) {
        this.pids.putAll(pids);
        this.intervaloMs = intervaloMs;
    }

    public synchronized void iniciar() {
        inicioNs = System.nanoTime();
        activo = true;
        muestrear(true);
        hilo = new Thread(() -> {
            while (activo) {
                try {
                    Thread.sleep(intervaloMs);
                } catch (InterruptedException e) {
                    return;
                }
                muestrear(false);
            }
        }, "recursos-muestreo");
        hilo.setDaemon(true);
        hilo.start();
    }

    /** Toma una última muestra y detiene el hilo. */
    public void detener() {
        activo = false;
        Thread h;
        synchronized (this) {
            h = hilo;
        }
        if (h != null) {
            h.interrupt();
            try {
                h.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        muestrear(false);
        synchronized (this) {
            finNs = System.nanoTime();
        }
    }

    private synchronized void muestrear(boolean primera) {
        Map<Long, Long> tasklist = null;
        for (Map.Entry<Integer, Long> e : pids.entrySet()) {
            Optional<ProcessHandle> ph = ProcessHandle.of(e.getValue());
            if (ph.isEmpty() || !ph.get().isAlive()) continue;
            Optional<Duration> cpu = ph.get().info().totalCpuDuration();
            if (cpu.isPresent()) {
                if (primera) cpuInicial.put(e.getKey(), cpu.get());
                cpuFinal.put(e.getKey(), cpu.get());
            }
            long rss = rssLinux(e.getValue());
            if (rss < 0) {
                if (tasklist == null) tasklist = memoriaWindows();
                Long m = tasklist.get(e.getValue());
                rss = m == null ? -1 : m;
            }
            if (rss >= 0) ramPico.merge(e.getKey(), rss, Math::max);
        }
    }

    /** Porcentaje de un núcleo, sumado entre procesos; NaN si no se pudo medir. */
    public synchronized double cpuPct() {
        double s = 0;
        int k = 0;
        for (Integer id : cpuFinal.keySet()) {
            Duration i = cpuInicial.get(id);
            if (i == null) continue; // proceso que no existía al empezar: se ignora
            s += cpuFinal.get(id).minus(i).toNanos();
            k++;
        }
        double seg = (finNs - inicioNs) / 1e9;
        if (k == 0 || seg <= 0) return Double.NaN;
        return s / 1e9 / seg * 100.0;
    }

    /** Megabytes (1 MB = 2^20 B) sumados entre procesos del pico visto; NaN si no se pudo medir. */
    public synchronized double ramMb() {
        if (ramPico.isEmpty()) return Double.NaN;
        long s = 0;
        for (long v : ramPico.values()) s += v;
        return s / 1048576.0;
    }

    /** Una línea por proceso: id, CPU (% de un núcleo) y RAM (MB). */
    public synchronized String detalle() {
        StringBuilder b = new StringBuilder();
        double seg = (finNs - inicioNs) / 1e9;
        for (Integer id : cpuFinal.keySet()) {
            Duration i = cpuInicial.get(id);
            if (i == null) continue;
            if (b.length() > 0) b.append("; ");
            double cpu = seg > 0 ? cpuFinal.get(id).minus(i).toNanos() / 1e9 / seg * 100.0 : Double.NaN;
            Long ram = ramPico.get(id);
            b.append("nodo ").append(id).append(" CPU ").append(Estadisticas.num(cpu, 0)).append(" % (")
                    .append(Estadisticas.num(cpuFinal.get(id).minus(i).toMillis() / 1000.0, 2)).append(" s de CPU), RAM ")
                    .append(ram == null ? "n/d" : Estadisticas.num(ram / 1048576.0, 0)).append(" MB");
        }
        return b.toString();
    }

    /** Cuántos procesos se midieron. */
    public synchronized int procesosMedidos() {
        return ramPico.size();
    }

    // ---------------------------------------------------------------- sistema operativo

    /** {@code VmRSS} en bytes, o -1 si no hay {@code /proc} (Windows, macOS). */
    static long rssLinux(long pid) {
        Path p = Paths.get("/proc", Long.toString(pid), "status");
        if (!Files.isReadable(p)) return -1;
        try {
            List<String> lineas = Files.readAllLines(p, StandardCharsets.UTF_8);
            for (String l : lineas) {
                if (l.startsWith("VmRSS:")) return kbABytes(l.substring(6));
            }
        } catch (IOException e) {
            return -1;
        }
        return -1;
    }

    /** Lee un número con unidad kB ({@code "  12345 kB"}) y lo da en bytes; -1 si no hay dígitos. */
    static long kbABytes(String texto) {
        StringBuilder d = new StringBuilder();
        for (char c : texto.toCharArray()) if (Character.isDigit(c)) d.append(c);
        if (d.length() == 0) return -1;
        return Long.parseLong(d.toString()) * 1024L;
    }

    /** PID a bytes del conjunto de trabajo, con {@code tasklist /FO CSV /NH}; vacío si no hay {@code tasklist}. */
    static Map<Long, Long> memoriaWindows() {
        Map<Long, Long> m = new HashMap<>();
        if (!System.getProperty("os.name", "").toLowerCase().contains("windows")) return m;
        try {
            Process pr = new ProcessBuilder("tasklist", "/FO", "CSV", "/NH").redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(pr.getInputStream(), Charset.defaultCharset()))) {
                String l;
                while ((l = r.readLine()) != null) {
                    long[] v = lineaTasklist(l);
                    if (v != null) m.put(v[0], v[1]);
                }
            }
            pr.waitFor();
        } catch (IOException e) {
            return m;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return m;
    }

    /**
     * {@code "java.exe","1234","Console","1","123,456 K"} a {@code {pid, bytes}}; {@code null} si no encaja. Los
     * separadores de miles dependen del idioma del sistema (coma, punto, espacio duro): se ignoran todos.
     */
    static long[] lineaTasklist(String linea) {
        String[] c = linea.split("\",\"");
        if (c.length < 5) return null;
        try {
            long pid = Long.parseLong(c[1].trim());
            StringBuilder d = new StringBuilder();
            for (char ch : c[4].toCharArray()) if (Character.isDigit(ch)) d.append(ch);
            if (d.length() == 0) return null;
            return new long[] {pid, Long.parseLong(d.toString()) * 1024L};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
