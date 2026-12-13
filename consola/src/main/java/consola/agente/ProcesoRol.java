package consola.agente;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Una encarnación de un rol: el {@link Process}, sus parámetros de arranque (para {@code AG_RESTART}), el búfer
 * circular con las últimas líneas de su salida y las últimas medidas de CPU y RAM.
 *
 * <p>Hilos: {@code lector-<rol>} (uno por proceso) copia stdout+stderr línea a línea al búfer y al archivo de log;
 * escribe bajo el candado {@code anillo}, que protege el búfer y nada más. {@code cpu}/{@code ram} los escribe solo
 * el muestreador del {@link GestorProcesos} y se leen desde otros hilos (por eso son {@code volatile}).
 */
final class ProcesoRol {
    static final int LARGO_MAX_LINEA = 2000;

    final String rol, algoritmo, corrida;
    final List<String> args, comando;
    final Process proceso;
    final ProcessHandle handle;
    final long inicioMs;
    final Path archivoLog;

    private final ArrayDeque<String> anillo = new ArrayDeque<>();
    private final int capacidad;

    volatile float cpu;
    volatile long ramBytes;
    // Solo el muestreador toca estos dos.
    long cpuPrevNanos = -1, relojPrevNanos;

    ProcesoRol(String rol, String algoritmo, String corrida, List<String> args, List<String> comando,
            Process proceso, int capacidad, Path archivoLog) {
        this.rol = rol;
        this.algoritmo = algoritmo;
        this.corrida = corrida;
        this.args = args;
        this.comando = comando;
        this.proceso = proceso;
        this.handle = proceso.toHandle();
        this.inicioMs = System.currentTimeMillis();
        this.capacidad = capacidad;
        this.archivoLog = archivoLog;
    }

    boolean viva() {
        return handle.isAlive();
    }

    long segundosActivo() {
        return Math.max(0, (System.currentTimeMillis() - inicioMs) / 1000);
    }

    /** Arranca el hilo que copia la salida del proceso. */
    void iniciarLector() {
        Thread t = new Thread(this::copiarSalida, "lector-" + rol);
        t.setDaemon(true);
        t.start();
    }

    private void copiarSalida() {
        BufferedWriter log = null;
        try {
            log = Files.newBufferedWriter(archivoLog, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            log.write("=== " + java.time.Instant.now() + " inicio de " + rol + ": " + String.join(" ", comando));
            log.newLine();
            log.flush();
        } catch (IOException e) {
            log = null; // sin archivo, el búfer sigue funcionando
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(proceso.getInputStream(), StandardCharsets.UTF_8))) {
            String linea;
            while ((linea = r.readLine()) != null) {
                if (linea.length() > LARGO_MAX_LINEA) linea = linea.substring(0, LARGO_MAX_LINEA) + "…";
                agregar(linea);
                if (log != null) {
                    try {
                        log.write(linea);
                        log.newLine();
                        log.flush();
                    } catch (IOException e) {
                        log = null;
                    }
                }
            }
        } catch (IOException e) {
            // el proceso murió y cerró el canal
        } finally {
            if (log != null) {
                try {
                    log.write("=== fin de " + rol + " (código " + codigoSalida() + ")");
                    log.newLine();
                    log.close();
                } catch (IOException ignorado) {
                    // nada que hacer
                }
            }
        }
    }

    private String codigoSalida() {
        try {
            return proceso.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) ? String.valueOf(proceso.exitValue()) : "?";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "?";
        }
    }

    private void agregar(String linea) {
        synchronized (anillo) {
            if (anillo.size() == capacidad) anillo.removeFirst();
            anillo.addLast(linea);
        }
    }

    /** Las últimas {@code n} líneas, de la más vieja a la más nueva. */
    List<String> ultimas(int n) {
        synchronized (anillo) {
            int saltar = Math.max(0, anillo.size() - n);
            List<String> out = new ArrayList<>(Math.min(n, anillo.size()));
            int i = 0;
            for (String l : anillo) if (i++ >= saltar) out.add(l);
            return out;
        }
    }
}
