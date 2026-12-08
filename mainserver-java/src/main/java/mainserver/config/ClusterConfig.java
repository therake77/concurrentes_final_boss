package mainserver.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Lee el archivo de configuración del protocolo 2 (docs/protocolo-cable.md §9): los nodos
 * {@code node.<id>=host:clientes:consenso:archivos}, los plazos de los clientes y cualquier otra clave con
 * prefijo ({@code raft.}, {@code vr.}, {@code tendermint.}, {@code files.}, {@code web.}) con su valor por defecto.
 * El algoritmo no va aquí: lo fija {@code --algorithm}.
 */
public final class ClusterConfig {

    /** Dirección de un nodo del clúster. */
    public static final class NodeAddress {
        public final int id;
        public final String host;
        public final int clientPort;
        public final int consensusPort;
        public final int filesPort;

        public NodeAddress(int id, String host, int clientPort, int consensusPort, int filesPort) {
            this.id = id;
            this.host = host;
            this.clientPort = clientPort;
            this.consensusPort = consensusPort;
            this.filesPort = filesPort;
        }

        @Override
        public String toString() {
            return "nodo " + id + " " + host + ":" + clientPort + ":" + consensusPort + ":" + filesPort;
        }
    }

    public final List<NodeAddress> nodes;
    public final int connectTimeoutMs;
    public final int requestTimeoutMs;
    private final Map<String, String> values;

    public ClusterConfig(List<NodeAddress> nodes, int connectTimeoutMs, int requestTimeoutMs) {
        this(nodes, connectTimeoutMs, requestTimeoutMs, Collections.<String, String>emptyMap());
    }

    public ClusterConfig(List<NodeAddress> nodes, int connectTimeoutMs, int requestTimeoutMs, Map<String, String> values) {
        this.nodes = Collections.unmodifiableList(new ArrayList<>(nodes));
        this.connectTimeoutMs = connectTimeoutMs;
        this.requestTimeoutMs = requestTimeoutMs;
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public static ClusterConfig load(Path file) throws IOException {
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Properties p = new Properties();
            p.load(r);
            return from(p);
        }
    }

    public static ClusterConfig load(InputStream in) throws IOException {
        Properties p = new Properties();
        p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        return from(p);
    }

    public static ClusterConfig from(Properties p) throws IOException {
        TreeMap<Integer, NodeAddress> map = new TreeMap<>();
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : new java.util.TreeSet<>(p.stringPropertyNames())) {
            String value = p.getProperty(key).trim();
            values.put(key, value);
            if (!key.startsWith("node.")) continue;
            int id;
            try {
                id = Integer.parseInt(key.substring(5));
            } catch (NumberFormatException e) {
                throw new IOException("clave inválida: " + key);
            }
            if (id < 1 || id > 255) throw new IOException(key + ": el id debe estar entre 1 y 255");
            String[] parts = value.split(":", -1);
            if (parts.length != 4) {
                throw new IOException(key + " debe ser host:puertoClientes:puertoConsenso:puertoArchivos");
            }
            if (parts[0].isEmpty()) throw new IOException(key + ": falta el host");
            try {
                map.put(id, new NodeAddress(id, parts[0], port(key, parts[1]), port(key, parts[2]), port(key, parts[3])));
            } catch (NumberFormatException e) {
                throw new IOException(key + ": puerto inválido");
            }
        }
        if (map.isEmpty()) throw new IOException("no hay nodos (node.<id>=host:clientes:consenso:archivos)");
        ClusterConfig base = new ClusterConfig(new ArrayList<>(map.values()), 0, 0, values);
        return new ClusterConfig(base.nodes, base.getInt("client.connect.timeout", 3000),
                base.getInt("client.request.timeout", 5000), values);
    }

    private static int port(String key, String s) throws IOException {
        int v = Integer.parseInt(s.trim());
        if (v < 1 || v > 65535) throw new IOException(key + ": puerto fuera de rango: " + v);
        return v;
    }

    public NodeAddress node(int id) {
        for (NodeAddress n : nodes) if (n.id == id) return n;
        return null;
    }

    /** Copia de esta configuración con otros nodos (los plazos y las claves con prefijo se conservan). */
    public ClusterConfig withNodes(List<NodeAddress> other) {
        return new ClusterConfig(other, connectTimeoutMs, requestTimeoutMs, values);
    }

    // ---------------------------------------------------------------- claves con prefijo

    public boolean has(String key) {
        return values.containsKey(key);
    }

    public String getString(String key, String defaultValue) {
        String v = values.get(key);
        return v == null ? defaultValue : v;
    }

    public int getInt(String key, int defaultValue) throws IOException {
        String v = values.get(key);
        if (v == null) return defaultValue;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IOException(key + ": se esperaba un entero y es «" + v + "»");
        }
    }

    public long getLong(String key, long defaultValue) throws IOException {
        String v = values.get(key);
        if (v == null) return defaultValue;
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new IOException(key + ": se esperaba un entero y es «" + v + "»");
        }
    }

    /** Todas las claves que empiezan con el prefijo (por ejemplo {@code "raft."}), con su valor. */
    public Map<String, String> withPrefix(String prefix) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : values.entrySet()) {
            if (e.getKey().startsWith(prefix)) out.put(e.getKey(), e.getValue());
        }
        return out;
    }
}
