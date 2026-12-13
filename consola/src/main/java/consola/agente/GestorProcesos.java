package consola.agente;

import consola.protocolo.Mensaje;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Lanza, mata y mide los procesos de los roles de la lista blanca ({@link ConfigAgente#roles}).
 *
 * <p>Hilos y candados:
 * <ul>
 *   <li>Hilos que llaman a los métodos: los del agente que atienden los comandos de la consola (uno por comando).</li>
 *   <li>{@code candados[rol]}: serializa iniciar, matar, detener y reiniciar del mismo rol (un rol, un proceso a la
 *       vez). Roles distintos no se bloquean entre sí. No protege la lectura de {@link #estado()} ni
 *       {@link #logs}: esas leen {@code procesos}, un {@code ConcurrentHashMap}.</li>
 *   <li>{@code muestreador}: hilo demonio que cada segundo mide CPU y RAM de los procesos vivos y deja los valores
 *       en campos {@code volatile} de {@link ProcesoRol}; no toma ningún candado de rol.</li>
 *   <li>Un {@code lector-<rol>} por proceso (en {@link ProcesoRol}).</li>
 * </ul>
 * Nada que no esté en la lista blanca se ejecuta jamás: el rol se busca primero en {@code config.roles}.
 */
public final class GestorProcesos {
    private static final Pattern NOMBRE_SEGURO = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern ALGORITMO = Pattern.compile("[a-z0-9_-]{0,32}");

    private final ConfigAgente config;
    private final Map<String, ProcesoRol> procesos = new ConcurrentHashMap<>();
    private final Map<String, Object> candados = new ConcurrentHashMap<>();
    private volatile boolean cerrado;
    private int ciclo;

    public GestorProcesos(ConfigAgente config) {
        this.config = config;
        Thread t = new Thread(this::muestrear, "muestreador");
        t.setDaemon(true);
        t.start();
    }

    private Object candado(String rol) {
        return candados.computeIfAbsent(rol, r -> new Object());
    }

    /** Los roles que este agente puede lanzar (la lista blanca), ordenados. */
    public List<String> rolesPermitidos() {
        return new ArrayList<>(new java.util.TreeSet<>(config.roles.keySet()));
    }

    private Plantilla plantillaDe(String rol) throws ErrorAgente {
        Plantilla p = config.roles.get(rol);
        if (p == null)
            throw new ErrorAgente(Mensaje.Error.ROL_NO_PERMITIDO, "el rol «" + rol + "» no está en la lista blanca de " + config.idPc);
        return p;
    }

    // ---------------------------------------------------------------------------------------------- comandos

    public void iniciar(String rol, String algoritmo, String corrida, List<String> args) throws ErrorAgente {
        Plantilla plantilla = plantillaDe(rol);
        if (!ALGORITMO.matcher(algoritmo).matches())
            throw new ErrorAgente(Mensaje.Error.MAL_FORMADA, "algoritmo inválido: «" + algoritmo + "»");
        if (!NOMBRE_SEGURO.matcher(corrida).matches() || corrida.equals(".") || corrida.equals(".."))
            throw new ErrorAgente(Mensaje.Error.MAL_FORMADA, "corrida inválida: «" + corrida + "»");
        for (String a : args)
            if (a.indexOf('\0') >= 0) throw new ErrorAgente(Mensaje.Error.MAL_FORMADA, "argumento con byte nulo");
        synchronized (candado(rol)) {
            ProcesoRol previo = procesos.get(rol);
            if (previo != null && previo.viva())
                throw new ErrorAgente(Mensaje.Error.YA_EN_EJECUCION, "el rol «" + rol + "» ya corre (pid " + previo.handle.pid() + ")");
            Path datos = config.datos.toAbsolutePath().normalize();
            Map<String, String> valores = new HashMap<>(config.variables);
            valores.put("java", Path.of(System.getProperty("java.home"), "bin", "java").toString());
            valores.put("sep", java.io.File.pathSeparator);
            valores.put("rol", rol);
            valores.put("pc", config.idPc);
            valores.put("algoritmo", algoritmo);
            valores.put("corrida", corrida);
            valores.put("datos", datos.toString());
            List<String> comando = plantilla.expandir(valores, args);
            Path dirLogs = datos.resolve(corrida).resolve("logs");
            Process proc;
            Path logFile = dirLogs.resolve(rol + ".log");
            try {
                Files.createDirectories(dirLogs);
                ProcessBuilder pb = new ProcessBuilder(comando);
                String dirRol = config.dirRol.get(rol);
                pb.directory(config.dirBase.resolve(dirRol == null ? "." : dirRol).toAbsolutePath().normalize().toFile());
                pb.redirectErrorStream(true);
                proc = pb.start();
                proc.getOutputStream().close(); // el hijo ve EOF en su entrada estándar
            } catch (IOException e) {
                throw new ErrorAgente(Mensaje.Error.FALLO_LANZAR, "no se pudo lanzar «" + rol + "»: " + e.getMessage());
            }
            ProcesoRol pr = new ProcesoRol(rol, algoritmo, corrida, List.copyOf(args), comando, proc, config.lineasLog, logFile);
            procesos.put(rol, pr);
            pr.iniciarLector();
            try {
                if (proc.waitFor(300, TimeUnit.MILLISECONDS)) {
                    // Murió al arrancar: se da un instante al lector para recoger el mensaje de error.
                    Thread.sleep(150);
                    List<String> cola = pr.ultimas(5);
                    throw new ErrorAgente(Mensaje.Error.FALLO_LANZAR, "«" + rol + "» terminó al arrancar (código "
                            + proc.exitValue() + ")" + (cola.isEmpty() ? "" : ": " + String.join(" | ", cola)));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Abrupto: {@code destroyForcibly} del proceso y de todos sus descendientes. */
    public void matar(String rol) throws ErrorAgente {
        plantillaDe(rol);
        synchronized (candado(rol)) {
            ProcesoRol pr = enEjecucion(rol);
            matarArbol(pr);
        }
    }

    /** Con gracia: {@code destroy} (SIGTERM; en Windows equivale a forzar) y, pasado el plazo, a la fuerza. */
    public void detener(String rol) throws ErrorAgente {
        plantillaDe(rol);
        synchronized (candado(rol)) {
            ProcesoRol pr = enEjecucion(rol);
            detenerArbol(pr);
        }
    }

    public void reiniciar(String rol) throws ErrorAgente {
        plantillaDe(rol);
        ProcesoRol previo;
        synchronized (candado(rol)) {
            previo = procesos.get(rol);
            if (previo == null) throw new ErrorAgente(Mensaje.Error.NO_EN_EJECUCION, "el rol «" + rol + "» nunca se inició");
            if (previo.viva()) detenerArbol(previo);
        }
        iniciar(rol, previo.algoritmo, previo.corrida, previo.args);
    }

    private ProcesoRol enEjecucion(String rol) throws ErrorAgente {
        ProcesoRol pr = procesos.get(rol);
        if (pr == null || !pr.viva())
            throw new ErrorAgente(Mensaje.Error.NO_EN_EJECUCION, "el rol «" + rol + "» no está en ejecución");
        return pr;
    }

    private void matarArbol(ProcesoRol pr) {
        List<ProcessHandle> hijos = pr.handle.descendants().toList(); // antes de matar al padre
        for (ProcessHandle h : hijos) h.destroyForcibly();
        pr.handle.destroyForcibly();
        esperar(pr, 5000);
    }

    private void detenerArbol(ProcesoRol pr) {
        List<ProcessHandle> hijos = pr.handle.descendants().toList();
        pr.handle.destroy();
        for (ProcessHandle h : hijos) h.destroy();
        if (!esperar(pr, config.stopTimeoutMs)) matarArbol(pr);
    }

    private static boolean esperar(ProcesoRol pr, long ms) {
        try {
            return pr.proceso.waitFor(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return !pr.viva();
        }
    }

    /** Filas de {@code AG_STATUS_RESP}: todos los roles iniciados alguna vez; {@code pid 0} si ya no corren. */
    public List<Mensaje.Proc> estado() {
        List<Mensaje.Proc> out = new ArrayList<>();
        for (Map.Entry<String, ProcesoRol> e : new TreeMap<>(procesos).entrySet()) {
            ProcesoRol pr = e.getValue();
            if (pr.viva()) out.add(new Mensaje.Proc(pr.rol, pr.handle.pid(), pr.segundosActivo(), pr.cpu, pr.ramBytes));
            else out.add(new Mensaje.Proc(pr.rol, 0, 0, 0f, 0));
        }
        return out;
    }

    /** Últimas {@code n} líneas del rol (de 1 a lo que quepa en una trama). */
    public List<String> logs(String rol, long n) throws ErrorAgente {
        plantillaDe(rol);
        ProcesoRol pr = procesos.get(rol);
        if (pr == null) throw new ErrorAgente(Mensaje.Error.NO_EN_EJECUCION, "el rol «" + rol + "» nunca se inició");
        List<String> ls = pr.ultimas((int) Math.max(1, Math.min(n, config.lineasLog)));
        // Cabe en una trama de 1 MiB: se descartan las más viejas hasta que quepa.
        long tam = 12;
        int desde = ls.size();
        while (desde > 0) {
            long t = ls.get(desde - 1).getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 2L;
            if (tam + t > 1_000_000) break;
            tam += t;
            desde--;
        }
        return new ArrayList<>(ls.subList(desde, ls.size()));
    }

    /** Mata a todos los procesos vivos (al cerrar el agente, si {@code agente.matar_al_salir}). */
    public void cerrar() {
        cerrado = true;
        for (ProcesoRol pr : procesos.values()) if (pr.viva()) matarArbol(pr);
    }

    // ---------------------------------------------------------------------------------------------- medición

    private void muestrear() {
        while (!cerrado) {
            try {
                Thread.sleep(1000);
                medir();
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // una medición fallida no debe matar al muestreador
            }
        }
    }

    private void medir() {
        ciclo++;
        long ahora = System.nanoTime();
        Map<ProcesoRol, List<ProcessHandle>> arboles = new HashMap<>();
        Set<Long> pids = new HashSet<>();
        for (ProcesoRol pr : procesos.values()) {
            if (!pr.viva()) continue;
            List<ProcessHandle> hs = new ArrayList<>();
            hs.add(pr.handle);
            pr.handle.descendants().forEach(hs::add);
            arboles.put(pr, hs);
            for (ProcessHandle h : hs) pids.add(h.pid());
            long cpuNs = 0;
            for (ProcessHandle h : hs) cpuNs += h.info().totalCpuDuration().map(java.time.Duration::toNanos).orElse(0L);
            if (pr.cpuPrevNanos >= 0 && ahora > pr.relojPrevNanos && cpuNs >= pr.cpuPrevNanos) {
                // Porcentaje de un núcleo: 100 = un núcleo entero; puede pasar de 100 con varios hilos.
                pr.cpu = (float) (100.0 * (cpuNs - pr.cpuPrevNanos) / (ahora - pr.relojPrevNanos));
            }
            pr.cpuPrevNanos = cpuNs;
            pr.relojPrevNanos = ahora;
        }
        // En Windows la RAM cuesta una llamada a tasklist: solo cada 3 ciclos.
        if (arboles.isEmpty() || (MedidorRecursos.esWindows() && ciclo % 3 != 1)) return;
        Map<Long, Long> rss = MedidorRecursos.rss(pids);
        for (Map.Entry<ProcesoRol, List<ProcessHandle>> e : arboles.entrySet()) {
            long suma = 0;
            for (ProcessHandle h : e.getValue()) suma += rss.getOrDefault(h.pid(), 0L);
            e.getKey().ramBytes = suma;
        }
    }
}
