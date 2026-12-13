package consola.central;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Archivo de despliegue: qué roles corren en qué PC, con qué algoritmo y corrida, y en qué orden (por etapas).
 *
 * <pre>
 * nombre=base-4pc
 * algoritmo=vr                  vr | tendermint | narwhal | hotstuff
 * corrida=auto                  nombre de corrida; "auto" = c&lt;AAAAMMDD-HHMMSS&gt;
 * token=cc4p1-demo              el de los agentes
 * puerto=7900                   dónde escucha la consola
 * cluster=config/cluster-lan.properties   node.&lt;id&gt;=host:clientes:consenso:archivos (como mainserver-java)
 * mainserver.rol=mainserver-{id}          nombre del rol de cada MainServer
 * pc.pc1.host=192.168.50.11               host de cada PC (para las esperas "puerto:")
 * etapa.1.nombre=mainservers
 * etapa.1.roles=pc1:mainserver-1,pc2:mainserver-2
 * etapa.1.espera=mainservers-activos      ninguna | pausa:&lt;s&gt; | mainservers-activos | puerto:&lt;pc|host&gt;:&lt;n&gt; (separadas por ;)
 * etapa.1.timeout=60                      segundos
 * args.&lt;rol&gt;=...  o  args.&lt;pc&gt;.&lt;rol&gt;=...   argumentos extra del rol (van al marcador {args} de su plantilla)
 * </pre>
 */
public final class Despliegue {
    public record Entrada(String pc, String rol, List<String> args) {}

    public record Etapa(int numero, String nombre, List<Entrada> roles, List<String> esperas, int timeoutS) {}

    /** Un MainServer del despliegue: su id, el rol y la PC que lo corre, y dónde atiende a los clientes. */
    public record Nodo(int id, String rol, String pc, String host, int puertoClientes) {}

    public final String nombre;
    public final String algoritmo;
    public final String corrida;
    public final String token;
    public final int puerto;
    public final String clusterRuta;
    public final String patronMainServer;
    public final Map<String, String> hosts;
    public final List<Etapa> etapas;
    public final List<Nodo> nodos;
    private final Properties crudo;

    private Despliegue(String nombre, String algoritmo, String corrida, String token, int puerto, String clusterRuta,
            String patron, Map<String, String> hosts, List<Etapa> etapas, List<Nodo> nodos, Properties crudo) {
        this.nombre = nombre;
        this.algoritmo = algoritmo;
        this.corrida = corrida;
        this.token = token;
        this.puerto = puerto;
        this.clusterRuta = clusterRuta;
        this.patronMainServer = patron;
        this.hosts = hosts;
        this.etapas = etapas;
        this.nodos = nodos;
        this.crudo = crudo;
    }

    public static Despliegue cargar(Path archivo) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(archivo, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        Path base = archivo.toAbsolutePath().getParent();
        return desde(p, base);
    }

    /** {@code baseCluster}: carpeta contra la que se busca {@code cluster=} si no existe relativo al directorio actual. */
    public static Despliegue desde(Properties p, Path baseCluster) throws IOException {
        String nombre = p.getProperty("nombre", "despliegue").trim();
        String alg = req(p, "algoritmo");
        if (!Set.of("vr", "tendermint", "narwhal", "hotstuff").contains(alg))
            throw new IOException("algoritmo debe ser vr, tendermint, narwhal o hotstuff: «" + alg + "»");
        String corrida = p.getProperty("corrida", "auto").trim();
        if (corrida.equals("auto") || corrida.isEmpty()) corrida = nombreCorrida();
        if (!corrida.matches("[A-Za-z0-9._-]{1,64}") || corrida.equals(".") || corrida.equals(".."))
            throw new IOException("corrida inválida: «" + corrida + "»");
        String token = req(p, "token");
        int puerto = Integer.parseInt(p.getProperty("puerto", "7900").trim());
        // El cluster se busca primero relativo al directorio actual y luego a la carpeta del despliegue; se guarda absoluto.
        Path rutaCluster = Path.of(req(p, "cluster"));
        if (!rutaCluster.isAbsolute() && !Files.exists(rutaCluster) && baseCluster != null
                && Files.exists(baseCluster.resolve(rutaCluster))) rutaCluster = baseCluster.resolve(rutaCluster);
        String clusterRuta = rutaCluster.toAbsolutePath().normalize().toString().replace('\\', '/');
        p = (Properties) p.clone();
        p.setProperty("cluster", clusterRuta);
        String patron = p.getProperty("mainserver.rol", "mainserver-{id}").trim();
        if (!patron.contains("{id}")) throw new IOException("mainserver.rol debe contener {id}");
        Map<String, String> hosts = new LinkedHashMap<>();
        for (String k : new TreeSet<>(p.stringPropertyNames()))
            if (k.startsWith("pc.") && k.endsWith(".host")) hosts.put(k.substring(3, k.length() - 5), p.getProperty(k).trim());

        TreeMap<Integer, Map<String, String>> porEtapa = new TreeMap<>();
        for (String k : p.stringPropertyNames()) {
            Matcher m = Pattern.compile("etapa\\.(\\d+)\\.(nombre|roles|espera|timeout)").matcher(k);
            if (m.matches()) porEtapa.computeIfAbsent(Integer.parseInt(m.group(1)), x -> new LinkedHashMap<>())
                    .put(m.group(2), p.getProperty(k).trim());
        }
        if (porEtapa.isEmpty()) throw new IOException("no hay etapas (etapa.<n>.roles=pc:rol,...)");
        List<Etapa> etapas = new ArrayList<>();
        for (Map.Entry<Integer, Map<String, String>> e : porEtapa.entrySet()) {
            Map<String, String> v = e.getValue();
            if (!v.containsKey("roles")) throw new IOException("etapa." + e.getKey() + ": falta roles");
            List<Entrada> entradas = new ArrayList<>();
            for (String it : v.get("roles").split(",")) {
                String s = it.trim();
                if (s.isEmpty()) continue;
                int i = s.indexOf(':');
                if (i <= 0 || i == s.length() - 1) throw new IOException("etapa." + e.getKey() + ": «" + s + "» debe ser pc:rol");
                String pc = s.substring(0, i), rol = s.substring(i + 1);
                String args = p.getProperty("args." + pc + "." + rol, p.getProperty("args." + rol, "")).trim();
                entradas.add(new Entrada(pc, rol, args.isEmpty() ? List.of() : tokens(args)));
            }
            List<String> esperas = new ArrayList<>();
            for (String s : v.getOrDefault("espera", "ninguna").split(";")) {
                String t = s.trim();
                if (t.isEmpty() || t.equals("ninguna")) continue;
                if (!(t.equals("mainservers-activos") || t.startsWith("pausa:") || t.startsWith("puerto:")))
                    throw new IOException("etapa." + e.getKey() + ": espera desconocida «" + t + "»");
                esperas.add(t);
            }
            int timeout = Integer.parseInt(v.getOrDefault("timeout", "60"));
            etapas.add(new Etapa(e.getKey(), v.getOrDefault("nombre", "etapa" + e.getKey()), entradas, esperas, timeout));
        }
        List<Nodo> nodos = nodosDe(p, baseCluster, clusterRuta, patron, etapas);
        return new Despliegue(nombre, alg, corrida, token, puerto, clusterRuta, patron, hosts, etapas, nodos, p);
    }

    static List<String> tokens(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean q = false, hay = false;
        for (char c : s.toCharArray()) {
            if (c == '"') {
                q = !q;
                hay = true;
            } else if (Character.isWhitespace(c) && !q) {
                if (hay) out.add(cur.toString());
                cur.setLength(0);
                hay = false;
            } else {
                cur.append(c);
                hay = true;
            }
        }
        if (hay) out.add(cur.toString());
        return out;
    }

    private static List<Nodo> nodosDe(Properties p, Path base, String clusterRuta, String patron, List<Etapa> etapas)
            throws IOException {
        Path ruta = Path.of(clusterRuta);
        Properties c = new Properties();
        try (Reader r = Files.newBufferedReader(ruta, StandardCharsets.UTF_8)) {
            c.load(r);
        } catch (IOException e) {
            throw new IOException("no se puede leer el cluster " + clusterRuta + ": " + e.getMessage());
        }
        Pattern rolPat = Pattern.compile(Pattern.quote(patron).replace("{id}", "\\E(\\d+)\\Q"));
        Map<Integer, Entrada> enDespliegue = new TreeMap<>();
        for (Etapa et : etapas)
            for (Entrada en : et.roles()) {
                Matcher m = rolPat.matcher(en.rol());
                if (m.matches()) enDespliegue.put(Integer.parseInt(m.group(1)), en);
            }
        List<Nodo> out = new ArrayList<>();
        for (Map.Entry<Integer, Entrada> e : enDespliegue.entrySet()) {
            String v = c.getProperty("node." + e.getKey());
            if (v == null) throw new IOException("el cluster " + clusterRuta + " no tiene node." + e.getKey());
            String[] partes = v.trim().split(":", -1);
            if (partes.length != 4) throw new IOException("node." + e.getKey() + " debe ser host:clientes:consenso:archivos");
            out.add(new Nodo(e.getKey(), e.getValue().rol(), e.getValue().pc(), partes[0], Integer.parseInt(partes[1])));
        }
        return Collections.unmodifiableList(out);
    }

    public Set<String> pcs() {
        Set<String> s = new LinkedHashSet<>();
        for (Etapa e : etapas) for (Entrada en : e.roles()) s.add(en.pc());
        return s;
    }

    public Nodo nodo(int id) {
        for (Nodo n : nodos) if (n.id() == id) return n;
        return null;
    }

    /** Entrada (pc, rol) de un rol del despliegue, o {@code null}. */
    public Entrada entradaDe(String rol) {
        for (Etapa e : etapas) for (Entrada en : e.roles()) if (en.rol().equals(rol)) return en;
        return null;
    }

    /** Copia con otro algoritmo y/o corrida. */
    public Despliegue con(String algoritmo, String corrida) throws IOException {
        Properties p = new Properties();
        p.putAll(crudo);
        if (algoritmo != null) p.setProperty("algoritmo", algoritmo);
        p.setProperty("corrida", corrida != null ? corrida : this.corrida);
        return desde(p, null);
    }

    /** Escribe el despliegue con la corrida ya resuelta, para que los comandos siguientes lo reutilicen. */
    public void guardar(Path destino) throws IOException {
        Properties p = new Properties();
        p.putAll(crudo);
        p.setProperty("corrida", corrida);
        p.setProperty("algoritmo", algoritmo);
        p.setProperty("cluster", clusterRuta); // absoluta: el archivo guardado vive en otra carpeta
        Files.createDirectories(destino.toAbsolutePath().getParent());
        try (java.io.Writer w = Files.newBufferedWriter(destino, StandardCharsets.UTF_8)) {
            p.store(w, "despliegue actual (generado por la consola)");
        }
    }

    public static String nombreCorrida() {
        return "c" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
    }

    private static String req(Properties p, String k) throws IOException {
        String v = p.getProperty(k);
        if (v == null || v.trim().isEmpty()) throw new IOException("falta " + k);
        return v.trim();
    }
}
