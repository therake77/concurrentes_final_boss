package consola.agente;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Memoria residente (RSS / working set) de un conjunto de pids, solo con el JDK y el SO.
 *
 * <ul>
 *   <li>Linux: {@code /proc/<pid>/status}, línea {@code VmRSS} (kB).</li>
 *   <li>Windows: una llamada a {@code tasklist /FO CSV /NH} por medición (columna "Mem Usage" = working set en kB;
 *       se leen solo los dígitos para no depender del separador de miles de la configuración regional). Cuesta
 *       entre 100 y 400 ms, por eso el muestreador la pide cada pocos segundos.</li>
 *   <li>Otros (macOS): {@code ps -o pid=,rss= -p ...}.</li>
 * </ul>
 * Límites: si el proceso no se puede leer (permisos, ya terminó), su RAM sale 0. La CPU no está aquí: la da
 * {@code ProcessHandle.Info.totalCpuDuration()}.
 */
final class MedidorRecursos {
    private MedidorRecursos() {}

    static boolean esWindows() {
        return "windows".equals(ConfigAgente.soLocal());
    }

    /** pid → bytes residentes; los pids ilegibles no aparecen. */
    static Map<Long, Long> rss(Collection<Long> pids) {
        Map<Long, Long> out = new HashMap<>();
        if (pids.isEmpty()) return out;
        String so = ConfigAgente.soLocal();
        try {
            if (so.equals("linux")) {
                for (long pid : pids) {
                    long kb = vmRssLinux(Path.of("/proc/" + pid + "/status"));
                    if (kb >= 0) out.put(pid, kb * 1024);
                }
            } else if (so.equals("windows")) {
                tasklist(pids, out);
            } else {
                ps(pids, out);
            }
        } catch (IOException | RuntimeException e) {
            // medición opcional: se queda en 0
        }
        return out;
    }

    static long vmRssLinux(Path status) {
        try {
            List<String> ls = Files.readAllLines(status, StandardCharsets.UTF_8);
            for (String l : ls) if (l.startsWith("VmRSS:")) return primerEntero(l.substring(6));
        } catch (IOException e) {
            // proceso terminado
        }
        return -1;
    }

    /** El primer grupo de dígitos de la cadena, o -1. */
    static long primerEntero(String s) {
        int i = 0;
        while (i < s.length() && !Character.isDigit(s.charAt(i))) i++;
        long v = 0;
        boolean hay = false;
        while (i < s.length() && Character.isDigit(s.charAt(i))) {
            v = v * 10 + (s.charAt(i++) - '0');
            hay = true;
        }
        return hay ? v : -1;
    }

    private static void tasklist(Collection<Long> pids, Map<Long, Long> out) throws IOException {
        Process p = new ProcessBuilder("tasklist", "/FO", "CSV", "/NH").redirectErrorStream(true).start();
        p.getOutputStream().close();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.ISO_8859_1))) {
            String l;
            while ((l = r.readLine()) != null) {
                long[] fila = filaTasklist(l);
                if (fila != null && pids.contains(fila[0])) out.put(fila[0], fila[1] * 1024);
            }
        }
        try {
            p.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        p.destroyForcibly();
    }

    /** {@code "java.exe","12345","Console","1","123,456 K"} → {pid, kB}; {@code null} si no es una fila. */
    static long[] filaTasklist(String linea) {
        String s = linea.trim();
        if (s.length() < 2 || s.charAt(0) != '"') return null;
        String[] c = s.substring(1, s.endsWith("\"") ? s.length() - 1 : s.length()).split("\",\"", -1);
        if (c.length < 5) return null;
        long pid = primerEntero(c[1]);
        StringBuilder dig = new StringBuilder();
        for (char ch : c[4].toCharArray()) if (Character.isDigit(ch)) dig.append(ch);
        if (pid < 0 || dig.length() == 0) return null;
        return new long[] {pid, Long.parseLong(dig.toString())};
    }

    private static void ps(Collection<Long> pids, Map<Long, Long> out) throws IOException {
        StringBuilder lista = new StringBuilder();
        for (long p : pids) lista.append(lista.length() == 0 ? "" : ",").append(p);
        Process p = new ProcessBuilder("ps", "-o", "pid=,rss=", "-p", lista.toString()).redirectErrorStream(true).start();
        p.getOutputStream().close();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                String[] c = l.trim().split("\\s+");
                if (c.length == 2) out.put(Long.parseLong(c[0]), Long.parseLong(c[1]) * 1024);
            }
        }
        p.destroyForcibly();
    }
}
