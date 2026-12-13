package mainserver.node;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import mainserver.camaras.Asignacion;
import mainserver.camaras.EstadoCamara;
import mainserver.camaras.ModuloCamaras;
import mainserver.camaras.ParametrosCamaras;
import mainserver.reconocimiento.Galeria;
import mainserver.reconocimiento.ModelosDetector;
import mainserver.reconocimiento.Reconocimiento;
import mainserver.reconocimiento.VistaCamaras;

/**
 * Une el módulo de cámaras con el nodo:
 *
 * <ul>
 *   <li><b>Asignación (D-12):</b> cada {@code reasignarMs} calcula, sobre la máquina de estados, qué cámaras del
 *       catálogo son de esta instancia ({@link Asignacion}) y agrega o quita las que cambiaron. Las vivas salen del
 *       log ({@code INSTANCE_DOWN}/{@code INSTANCE_UP}), nunca de la vista local.
 *   <li><b>Estado para el pipeline:</b> el detector vigente y la galería se copian al aplicarse
 *       {@code MODEL_ACTIVE} o {@code PERSON_ADD}, así el pipeline no toma el candado de la máquina de estados en
 *       cada frame.
 *   <li><b>Salud del módulo (D-26):</b> {@link #sano()} es falso si la biblioteca del detector no carga; entonces
 *       {@link Latidos} propone {@code INSTANCE_DOWN} con motivo 2 y las cámaras pasan a otra instancia.
 *   <li><b>Métricas (D-31):</b> cada {@code metricasMs} agrega una línea por cámara a
 *       {@code <data>/<corrida>/metricas-<id>.csv} (contadores acumulados desde que la cámara es de esta
 *       instancia; p50/p99 de las últimas 4096 latencias) y cada latencia frame → commit a
 *       {@code latencias-<id>.csv}, para cortarlas por ventana en {@code bench/barrido}.
 * </ul>
 *
 * <p><b>Hilos:</b> {@code camaras-nodo} (daemon) para la reasignación y las métricas, además de los del módulo de
 * cámaras. <b>Candados:</b> {@code asignadas} solo la toca ese hilo; la galería y el detector vigentes son
 * {@code volatile} (los escribe el aplicador y los leen los hilos de las cámaras).
 */
final class CamarasNodo implements AutoCloseable, Reconocimiento.Estado {
    private final Node node;
    private final ModuloCamaras modulo;
    private final Reconocimiento reconocimiento;
    private final ModelosDetector modelos;
    private final long reasignarMs, metricasMs;
    private final Map<Integer, String> asignadas = new HashMap<>();
    private final Set<Integer> urlsMalas = new HashSet<>();
    private final ScheduledExecutorService hilo = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "camaras-nodo");
        t.setDaemon(true);
        return t;
    });
    private volatile Galeria galeria = Galeria.VACIA;
    private volatile byte[] shaDetector;
    private BufferedWriter metricas;
    private BufferedWriter latencias;

    CamarasNodo(Node node, ParametrosCamaras pc, Reconocimiento.Parametros rp, Reconocimiento.Servicios servicios,
            ModelosDetector modelos, long reasignarMs, long metricasMs) {
        this.node = node;
        this.modelos = modelos;
        this.reasignarMs = reasignarMs;
        this.metricasMs = metricasMs;
        this.reconocimiento = new Reconocimiento(rp, this, servicios, modelos, new VistaCamaras());
        this.modulo = new ModuloCamaras(pc, reconocimiento);
    }

    void iniciar() {
        actualizarEstado();
        node.applier.alAplicar(a -> {
            if (a.resultado() != StateMachine.OK || a.entrada().length == 0) return;
            int tipo = a.entrada()[0] & 0xFF;
            if (tipo == MaquinaEstados.MODEL_ACTIVE || tipo == MaquinaEstados.PERSON_ADD) actualizarEstado();
        });
        hilo.scheduleWithFixedDelay(this::reasignar, 0, reasignarMs, TimeUnit.MILLISECONDS);
        if (metricasMs > 0) hilo.scheduleWithFixedDelay(this::escribirMetricas, metricasMs, metricasMs, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------------ Reconocimiento.Estado

    @Override
    public byte[] shaDetector() {
        return shaDetector;
    }

    @Override
    public Galeria galeria() {
        return galeria;
    }

    /** Copia el detector vigente y la galería desde la máquina de estados (en el hilo del aplicador). */
    private void actualizarEstado() {
        MaquinaEstados sm = node.sm;
        byte[] det;
        Galeria g;
        synchronized (sm) {
            det = sm.versionDetector() == 0 ? null : sm.shaDetector();
            int v = sm.versionEmbeddings();
            List<Galeria.Persona> ps = new ArrayList<>();
            for (MaquinaEstados.Persona p : sm.personas()) ps.add(new Galeria.Persona(p.id(), p.nombre(), p.prototipo()));
            g = v == 0 ? Galeria.VACIA : new Galeria(v, sm.shaEmbeddings(v), ps);
        }
        shaDetector = det;
        galeria = g;
    }

    // ------------------------------------------------------------------ asignación (D-12)

    private void reasignar() {
        try {
            MaquinaEstados sm = node.sm;
            Map<Integer, String> deseadas = new HashMap<>();
            synchronized (sm) {
                int n = sm.instancias();
                for (MaquinaEstados.Camara c : sm.camaras()) {
                    if (Asignacion.dueno(c.id(), n, sm::viva) == node.self) deseadas.put(c.id(), c.url());
                }
            }
            for (Integer c : new ArrayList<>(asignadas.keySet())) {
                if (!deseadas.containsKey(c) || !deseadas.get(c).equals(asignadas.get(c))) {
                    modulo.quitar(c);
                    reconocimiento.olvidar(c);
                    asignadas.remove(c);
                    Node.log("camaras: la cámara " + c + " deja de ser de esta instancia");
                }
            }
            for (Map.Entry<Integer, String> e : deseadas.entrySet()) {
                if (asignadas.containsKey(e.getKey())) continue;
                try {
                    modulo.agregar(e.getKey(), e.getValue());
                    asignadas.put(e.getKey(), e.getValue());
                    urlsMalas.remove(e.getKey());
                    Node.log("camaras: atiendo la cámara " + e.getKey() + " (" + e.getValue() + ")");
                } catch (IllegalArgumentException ex) {
                    if (urlsMalas.add(e.getKey())) {
                        Node.log("camaras: no se puede atender la cámara " + e.getKey() + ": " + ex.getMessage());
                    }
                }
            }
        } catch (RuntimeException e) {
            Node.log("camaras: error al reasignar: " + e);
        }
    }

    /** El módulo de cámaras puede trabajar (la biblioteca del detector carga). Una cámara caída no cuenta (D-26). */
    boolean sano() {
        return !modelos.bibliotecaRota();
    }

    String motivoFalla() {
        return modelos.error();
    }

    VistaCamaras vista() {
        return reconocimiento.vista();
    }

    List<EstadoCamara> estados() {
        return modulo.estados();
    }

    // ------------------------------------------------------------------ métricas (D-31)

    private void escribirMetricas() {
        try {
            if (metricas == null) {
                Path dir = node.dataDir.resolve(node.run);
                Files.createDirectories(dir);
                Path f = dir.resolve("metricas-" + node.self + ".csv");
                boolean nuevo = !Files.exists(f);
                metricas = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
                if (nuevo) {
                    metricas.write("horaMs,instancia,camara,conexion,leidos,aceptados,procesados,descartadosCola,"
                            + "erroresProceso,conCaras,sinIA,eventos,propuestas,confirmadas,fallidas,latP50ms,"
                            + "latP99ms,cpuProceso,heapMB\n");
                }
            }
            long ahora = System.currentTimeMillis();
            double cpu = cpuProceso();
            long heap = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20;
            Map<Integer, VistaCamaras.Contadores> cs = reconocimiento.vista().todosLosContadores();
            for (EstadoCamara e : modulo.estados()) {
                VistaCamaras.Contadores c = cs.getOrDefault(e.camara(), new VistaCamaras.Contadores());
                metricas.write(String.format(Locale.ROOT,
                        "%d,%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f,%d%n", ahora, node.self, e.camara(),
                        e.conexion(), e.framesLeidos(), e.framesAceptados(), e.framesProcesados(),
                        e.framesDescartados(), e.erroresProceso(), c.conCaras.get(), c.sinIA.get(), c.eventos.get(),
                        c.propuestas.get(), c.confirmadas.get(), c.fallidas.get(), c.latencias.percentil(0.5),
                        c.latencias.percentil(0.99), cpu, heap));
            }
            metricas.flush();
            List<VistaCamaras.Muestra> ms = reconocimiento.vista().sacarMuestras();
            if (latencias == null) {
                Path f = node.dataDir.resolve(node.run).resolve("latencias-" + node.self + ".csv");
                boolean nuevo = !Files.exists(f);
                latencias = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
                if (nuevo) latencias.write("horaCommitMs,instancia,camara,latenciaMs\n");
            }
            for (VistaCamaras.Muestra m : ms) {
                latencias.write(m.horaMs() + "," + node.self + "," + m.camara() + "," + m.latenciaMs() + "\n");
            }
            latencias.flush();
        } catch (IOException | RuntimeException e) {
            Node.log("camaras: no se pudieron escribir las métricas: " + e);
        }
    }

    /**
     * El JPEG tal cual si entra en un blob del almacén ({@code max} bytes); si no, recomprimido con menos calidad.
     * {@code null} si ni así entra o no se puede leer.
     */
    static byte[] ajustarJpeg(byte[] jpeg, int max) {
        if (jpeg.length <= max) return jpeg;
        try {
            java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpeg));
            if (img == null) return null;
            for (float calidad : new float[] {0.75f, 0.5f, 0.3f}) {
                javax.imageio.ImageWriter w = javax.imageio.ImageIO.getImageWritersByFormatName("jpeg").next();
                javax.imageio.ImageWriteParam p = w.getDefaultWriteParam();
                p.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
                p.setCompressionQuality(calidad);
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                try (javax.imageio.stream.ImageOutputStream ios = javax.imageio.ImageIO.createImageOutputStream(out)) {
                    w.setOutput(ios);
                    w.write(null, new javax.imageio.IIOImage(img, null, null), p);
                } finally {
                    w.dispose();
                }
                if (out.size() <= max) return out.toByteArray();
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    /** Carga de CPU del proceso (0–1, sobre todos los núcleos), o -1 si la JVM no la informa. */
    static double cpuProceso() {
        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean s) return s.getProcessCpuLoad();
        return -1;
    }

    @Override
    public void close() {
        hilo.shutdownNow();
        modulo.close();
        modelos.close();
    }
}
