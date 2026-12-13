package consenso;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Línea de tiempo de commits: cuántos {@code SUBMIT_OK} llegaron en cada intervalo de {@link #CUBETA_MS} ms, con la
 * hora de reloj ({@code epoch ms}). La guarda cada corrida ({@code acks.csv}); sirve para medir DESPUÉS el tiempo
 * de recuperación contra una falla que provocó otra herramienta (la consola de despliegue, D-17) en máquinas
 * remotas, con su sello de tiempo: {@code --analizar-falla acks.csv --evento-falla <epochMs|ISO-8601>}.
 *
 * <p>Límites de la medida: la resolución es una cubeta (10 ms) y exige relojes sincronizados entre la máquina del
 * banco y la que registró el evento (D-19). Además, los {@code SUBMIT_OK} que ya venían en camino cuando ocurrió la
 * falla pueden caer después del sello y acortar el tiempo; la medida en vivo de {@link Generador} (envíos posteriores
 * a la falla) no tiene ese sesgo.
 *
 * <p>Funciones puras; sin hilos.
 */
public final class LineaTiempo {
    private LineaTiempo() {}

    public static final long CUBETA_MS = 10;

    /** Cubetas no vacías: {@code epochMs de inicio de la cubeta} a número de commits. */
    public static TreeMap<Long, Long> cubetas(long inicioEpochMs, long inicioNs, long[] acksNs) {
        TreeMap<Long, Long> m = new TreeMap<>();
        for (long a : acksNs) {
            long ms = inicioEpochMs + (a - inicioNs) / 1_000_000L;
            long c = Math.floorDiv(ms, CUBETA_MS) * CUBETA_MS;
            m.merge(c, 1L, Long::sum);
        }
        return m;
    }

    public static void escribir(Path archivo, TreeMap<Long, Long> cubetas) throws IOException {
        StringBuilder b = new StringBuilder("epoch_ms,commits\n");
        for (Map.Entry<Long, Long> e : cubetas.entrySet()) b.append(e.getKey()).append(',').append(e.getValue()).append('\n');
        Path dir = archivo.toAbsolutePath().getParent();
        if (dir != null) Files.createDirectories(dir);
        Files.write(archivo, b.toString().getBytes(StandardCharsets.UTF_8));
    }

    public static TreeMap<Long, Long> leer(Path archivo) throws IOException {
        TreeMap<Long, Long> m = new TreeMap<>();
        try (BufferedReader r = Files.newBufferedReader(archivo, StandardCharsets.UTF_8)) {
            String l = r.readLine();
            if (l == null || !l.startsWith("epoch_ms")) throw new IOException("no es una línea de tiempo: " + archivo);
            while ((l = r.readLine()) != null) {
                if (l.isBlank()) continue;
                String[] t = l.split(",");
                if (t.length != 2) throw new IOException("línea inválida: " + l);
                m.put(Long.parseLong(t[0].trim()), Long.parseLong(t[1].trim()));
            }
        }
        return m;
    }

    /**
     * Milisegundos desde {@code eventoEpochMs} hasta el primer commit de una cubeta que empieza después del evento;
     * -1 si no hubo ninguno.
     */
    public static long recuperacionMs(TreeMap<Long, Long> cubetas, long eventoEpochMs) {
        Long k = cubetas.higherKey(eventoEpochMs);
        return k == null ? -1 : k - eventoEpochMs;
    }

    /** Mayor silencio (ms) entre cubetas consecutivas no vacías; 0 si hay menos de dos. */
    public static long silencioMaxMs(TreeMap<Long, Long> cubetas) {
        long max = 0;
        Long prev = null;
        for (Long k : cubetas.keySet()) {
            if (prev != null) max = Math.max(max, k - prev - CUBETA_MS);
            prev = k;
        }
        return Math.max(0, max);
    }

    /** Acepta {@code epoch ms} (solo dígitos) o un instante ISO-8601 ({@code 2026-12-13T10:15:30.250Z}). */
    public static long instante(String texto) {
        String t = texto.trim();
        if (t.matches("\\d+")) return Long.parseLong(t);
        return Instant.parse(t).toEpochMilli();
    }

    /** Para pruebas: lista de pares. */
    static List<long[]> pares(TreeMap<Long, Long> m) {
        List<long[]> v = new ArrayList<>();
        for (Map.Entry<Long, Long> e : m.entrySet()) v.add(new long[] {e.getKey(), e.getValue()});
        return v;
    }
}
