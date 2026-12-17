package consola.app;

import java.io.IOException;
import java.io.Reader;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/**
 * Archivo de red: el {@code cluster.properties} de MainServer ({@code node.<id>=host:clientes:consenso:archivos},
 * {@code ai.controller.1/2=host:puerto}) con dos claves más, {@code consola.lider=<id>} y {@code consola.token=<texto>};
 * opcionales {@code consola.ventanas=false}, {@code consola.workers=1,2,3} y {@code consola.camaras=1,2,3}.
 *
 * <p>De ese único archivo salen la configuración del agente de cada PC y, en la líder, el despliegue por etapas
 * (MainServer → AIController → AIWorker → cámaras → pasarela). Cada PC se reconoce por su IP. Sin hilos ni estado
 * compartido: es un valor inmutable.
 */
public final class Red {
    public final Path archivo;
    public final Path raiz;
    public final TreeMap<Integer, String> nodos = new TreeMap<>();
    public final int lider;
    public final String token;
    public final boolean ventanas;
    public final Set<Integer> workers, camaras;
    public final String ctrlAHost, ctrlBHost;
    public final int ctrlAPuerto, ctrlBPuerto;
    /** Id de esta PC según sus IP; 0 si ninguna IP del archivo es local. */
    public final int yo;

    private Red(Path archivo, Path raiz, Properties p, Set<String> ipsLocales) throws IOException {
        this.archivo = archivo.toAbsolutePath().normalize();
        this.raiz = raiz.toAbsolutePath().normalize();
        for (String k : p.stringPropertyNames()) {
            if (!k.matches("node\\.\\d+")) continue;
            String host = p.getProperty(k).trim().split(":")[0];
            nodos.put(Integer.parseInt(k.substring(5)), host);
        }
        if (nodos.isEmpty()) throw new IOException("no hay node.<id> en " + archivo);
        lider = entero(p, "consola.lider");
        if (!nodos.containsKey(lider)) throw new IOException("consola.lider=" + lider + " no es un node.<id>");
        token = req(p, "consola.token");
        ventanas = !"false".equalsIgnoreCase(p.getProperty("consola.ventanas", "true").trim());
        workers = lista(p, "consola.workers");
        camaras = lista(p, "consola.camaras");
        String[] a = hostPuerto(p.getProperty("ai.controller.1")), b = hostPuerto(p.getProperty("ai.controller.2"));
        ctrlAHost = a == null ? null : a[0];
        ctrlAPuerto = a == null ? 0 : Integer.parseInt(a[1]);
        ctrlBHost = b == null ? null : b[0];
        ctrlBPuerto = b == null ? 0 : Integer.parseInt(b[1]);
        int id = 0;
        for (var e : nodos.entrySet()) if (ipsLocales.contains(e.getValue())) id = e.getKey();
        yo = id;
    }

    public static Red cargar(Path archivo, Path raiz) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(archivo, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return new Red(archivo, raiz, p, ipsLocales());
    }

    public static Set<String> ipsLocales() {
        Set<String> s = new LinkedHashSet<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress ia : Collections.list(ni.getInetAddresses())) s.add(ia.getHostAddress());
        } catch (IOException ignorada) {
            // sin interfaces legibles: no se reconoce ninguna PC
        }
        return s;
    }

    public String ip(int id) {
        return nodos.get(id);
    }

    private int pcDe(String host) {
        if (host == null) return 0;
        for (var e : nodos.entrySet()) if (e.getValue().equals(host)) return e.getKey();
        return 0;
    }

    public int pcControllerA() { return pcDe(ctrlAHost); }

    public int pcControllerB() { return pcDe(ctrlBHost); }

    private boolean conWorker(int id) { return workers.isEmpty() || workers.contains(id); }

    private boolean conCamara(int id) { return camaras.isEmpty() || camaras.contains(id); }

    /** Configuración del agente de la PC {@code id} (formato de {@code ConfigAgente}). */
    public Properties agente(int id) {
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        String ext = win ? ".exe" : "";
        Properties p = new Properties();
        p.setProperty("agente.id", "pc" + id);
        p.setProperty("agente.token", token);
        p.setProperty("consola.host", ip(lider));
        p.setProperty("consola.puerto", "7900");
        p.setProperty("agente.datos", raiz.resolve("data/consola").toString());
        p.setProperty("agente.dir", raiz.toString());
        p.setProperty("agente.matar_al_salir", "true");
        p.setProperty("var.cluster", archivo.toString());
        p.setProperty("var.ms_clases", "mainserver-java/build/classes");
        p.setProperty("var.biblioteca", "detector-rust/target/release");
        p.setProperty("rol.mainserver-" + id + ".cmd", "{java} --enable-native-access=ALL-UNNAMED -Djava.library.path={biblioteca}"
                + " -cp {ms_clases} mainserver.node.Main --config {cluster} --id " + id
                + " --algorithm {algoritmo} --run {corrida} --data {datos} {args}");
        if (id == pcControllerA())
            p.setProperty("rol.aicontroller-a.cmd", "aicontroller-go/build/aicontroller" + ext + " servir --id A --datos data/aicontroller-A {args}");
        if (id == pcControllerB())
            p.setProperty("rol.aicontroller-b.cmd", "aicontroller-go/build/aicontroller" + ext
                    + " servir --id B --datos data/aicontroller-B --par " + ctrlAHost + ":" + (ctrlAPuerto + 2) + " {args}");
        if (conWorker(id) && ctrlAHost != null) {
            String w = "--controlador " + ctrlAHost + ":" + (ctrlAPuerto + 1);
            if (ctrlBHost != null) w += " --controlador " + ctrlBHost + ":" + (ctrlBPuerto + 1);
            p.setProperty("rol.aiworker.cmd", "aiworker-cpp/build/aiworker" + ext + " --id pc" + id + "-w1 " + w + " {args}");
        }
        if (conCamara(id))
            p.setProperty("rol.camara.cmd", "camara-web-cpp/build/camara-web" + ext + " --ancho 640 --alto 480 {args}");
        if (id == lider)
            p.setProperty("rol.pasarela.cmd", "{java} -cp {ms_clases} mainserver.pasarela.Main --config {cluster}"
                    + " --port 8080 --static cliente-web --bind 0.0.0.0");
        return p;
    }

    /** Despliegue por etapas que maneja la líder (formato de {@code Despliegue}). */
    public Properties despliegue() {
        Properties p = new Properties();
        p.setProperty("nombre", "red");
        p.setProperty("algoritmo", "vr");
        p.setProperty("corrida", "auto");
        p.setProperty("token", token);
        p.setProperty("puerto", "7900");
        p.setProperty("cluster", archivo.toString());
        p.setProperty("mainserver.rol", "mainserver-{id}");
        List<String> ms = new ArrayList<>(), ws = new ArrayList<>(), cs = new ArrayList<>();
        for (int id : nodos.keySet()) {
            p.setProperty("pc.pc" + id + ".host", ip(id));
            if (!ventanas) p.setProperty("args.mainserver-" + id, "--sin-ventana");
            ms.add("pc" + id + ":mainserver-" + id);
            if (conWorker(id)) ws.add("pc" + id + ":aiworker");
            if (conCamara(id)) cs.add("pc" + id + ":camara");
        }
        int n = 1;
        etapa(p, n++, "mainservers", String.join(",", ms), "mainservers-activos", 90);
        int a = pcControllerA(), b = pcControllerB();
        if (a != 0) {
            String r = "pc" + a + ":aicontroller-a", e = "puerto:pc" + a + ":" + ctrlAPuerto;
            if (b != 0) {
                r += ",pc" + b + ":aicontroller-b";
                e += ";puerto:pc" + b + ":" + ctrlBPuerto;
            }
            etapa(p, n++, "aicontrollers", r, e, 30);
            if (!ws.isEmpty()) etapa(p, n++, "aiworkers", String.join(",", ws), "pausa:2", 30);
        }
        if (!cs.isEmpty()) etapa(p, n++, "camaras", String.join(",", cs), "pausa:2", 20);
        etapa(p, n, "pasarela", "pc" + lider + ":pasarela", "puerto:pc" + lider + ":8080", 20);
        return p;
    }

    private static void etapa(Properties p, int n, String nombre, String roles, String espera, int timeout) {
        p.setProperty("etapa." + n + ".nombre", nombre);
        p.setProperty("etapa." + n + ".roles", roles);
        p.setProperty("etapa." + n + ".espera", espera);
        p.setProperty("etapa." + n + ".timeout", Integer.toString(timeout));
    }

    private static String[] hostPuerto(String v) {
        if (v == null || v.isBlank()) return null;
        String[] s = v.trim().split(":");
        return s.length == 2 ? s : null;
    }

    private static Set<Integer> lista(Properties p, String k) {
        Set<Integer> s = new LinkedHashSet<>();
        for (String x : p.getProperty(k, "").split(",")) if (!x.isBlank()) s.add(Integer.parseInt(x.trim()));
        return s;
    }

    private static String req(Properties p, String k) throws IOException {
        String v = p.getProperty(k);
        if (v == null || v.isBlank()) throw new IOException("falta " + k + " en el archivo de red");
        return v.trim();
    }

    private static int entero(Properties p, String k) throws IOException {
        try {
            return Integer.parseInt(req(p, k));
        } catch (NumberFormatException e) {
            throw new IOException(k + " debe ser un número");
        }
    }
}
