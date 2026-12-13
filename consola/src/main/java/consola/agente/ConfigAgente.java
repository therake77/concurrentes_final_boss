package consola.agente;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Configuración local del agente (archivo {@code .properties}; en Windows las rutas con {@code /}).
 *
 * <pre>
 * agente.id=pc1                       identificador de la PC (único en el despliegue)
 * agente.so=                          opcional: linux | windows | mac (se detecta)
 * agente.token=secreto                debe coincidir con el de la consola
 * consola.host=192.168.50.11          dónde escucha la consola
 * consola.puerto=7900
 * agente.datos=data                   carpeta de datos de ejecución (los logs van a datos/&lt;corrida&gt;/logs/)
 * agente.dir=.                        directorio de trabajo de los procesos (relativo al del agente)
 * agente.matar_al_salir=true          al cerrar el agente, mata a los procesos que lanzó
 * agente.logs.lineas=2000             líneas por rol en el búfer circular
 * agente.stop.timeout_ms=5000         espera de AG_STOP antes de forzar
 * var.&lt;nombre&gt;=valor                  marcadores {nombre} para las plantillas
 * rol.&lt;nombre&gt;.cmd=...                lista blanca: solo los roles con esta clave pueden lanzarse
 * rol.&lt;nombre&gt;.dir=...                opcional: directorio de trabajo de ese rol
 * </pre>
 */
public final class ConfigAgente {
    public final String idPc;
    public final String so;
    public final String token;
    public final String consolaHost;
    public final int consolaPuerto;
    public final Path datos;
    public final Path dirBase;
    public final boolean matarAlSalir;
    public final int lineasLog;
    public final long stopTimeoutMs;
    public final Map<String, String> variables;
    /** La lista blanca: rol → plantilla. Ordenada por nombre. */
    public final Map<String, Plantilla> roles;
    public final Map<String, String> dirRol;

    public ConfigAgente(String idPc, String so, String token, String consolaHost, int consolaPuerto, Path datos,
            Path dirBase, boolean matarAlSalir, int lineasLog, long stopTimeoutMs, Map<String, String> variables,
            Map<String, Plantilla> roles, Map<String, String> dirRol) {
        this.idPc = idPc;
        this.so = so;
        this.token = token;
        this.consolaHost = consolaHost;
        this.consolaPuerto = consolaPuerto;
        this.datos = datos;
        this.dirBase = dirBase;
        this.matarAlSalir = matarAlSalir;
        this.lineasLog = lineasLog;
        this.stopTimeoutMs = stopTimeoutMs;
        this.variables = variables;
        this.roles = roles;
        this.dirRol = dirRol;
    }

    public static String soLocal() {
        String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (n.contains("win")) return "windows";
        if (n.contains("mac") || n.contains("darwin")) return "mac";
        return "linux";
    }

    public static ConfigAgente cargar(Path archivo) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(archivo, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return desde(p);
    }

    public static ConfigAgente desde(Properties p) throws IOException {
        String id = req(p, "agente.id");
        if (!id.matches("[A-Za-z0-9._-]{1,32}")) throw new IOException("agente.id inválido: " + id);
        String so = p.getProperty("agente.so", "").trim();
        if (so.isEmpty()) so = soLocal();
        String token = req(p, "agente.token");
        String host = p.getProperty("consola.host", "127.0.0.1").trim();
        int puerto = entero(p, "consola.puerto", 7900);
        Path datos = Path.of(p.getProperty("agente.datos", "data").trim());
        Path dir = Path.of(p.getProperty("agente.dir", ".").trim());
        boolean matar = Boolean.parseBoolean(p.getProperty("agente.matar_al_salir", "true").trim());
        int lineas = entero(p, "agente.logs.lineas", 2000);
        long stop = entero(p, "agente.stop.timeout_ms", 5000);
        Map<String, String> vars = new TreeMap<>();
        for (String k : p.stringPropertyNames())
            if (k.startsWith("var.")) vars.put(k.substring(4), p.getProperty(k).trim());
        Map<String, Plantilla> roles = new LinkedHashMap<>();
        Map<String, String> dirs = new LinkedHashMap<>();
        for (String k : new java.util.TreeSet<>(p.stringPropertyNames())) {
            if (!k.startsWith("rol.")) continue;
            if (k.endsWith(".cmd")) {
                String rol = k.substring(4, k.length() - 4);
                if (!rol.matches("[A-Za-z0-9._-]{1,48}")) throw new IOException("nombre de rol inválido: " + rol);
                try {
                    roles.put(rol, Plantilla.analizar(p.getProperty(k).trim(), vars.keySet()));
                } catch (IllegalArgumentException e) {
                    throw new IOException(k + ": " + e.getMessage());
                }
            } else if (k.endsWith(".dir")) {
                dirs.put(k.substring(4, k.length() - 4), p.getProperty(k).trim());
            }
        }
        return new ConfigAgente(id, so, token, host, puerto, datos, dir, matar, Math.max(10, lineas),
                Math.max(100, stop), vars, roles, dirs);
    }

    private static String req(Properties p, String k) throws IOException {
        String v = p.getProperty(k);
        if (v == null || v.trim().isEmpty()) throw new IOException("falta " + k);
        return v.trim();
    }

    private static int entero(Properties p, String k, int def) throws IOException {
        String v = p.getProperty(k);
        if (v == null) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IOException(k + ": se esperaba un entero y es «" + v + "»");
        }
    }
}
