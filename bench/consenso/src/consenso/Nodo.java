package consenso;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Dirección de una instancia del clúster y lectura de la lista de instancias: el mismo archivo de configuración
 * que reciben las instancias ({@code node.<id>=host:puertoClientes:puertoConsenso:puertoArchivos}) o una lista
 * {@code host:puerto,host:puerto,…} con ids 1, 2, … en ese orden.
 */
public record Nodo(int id, String host, int puertoClientes, int puertoConsenso, int puertoArchivos) {

    @Override
    public String toString() {
        return "nodo " + id + " " + host + ":" + puertoClientes;
    }

    public static List<Nodo> deArchivo(Path archivo) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(archivo, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        TreeMap<Integer, Nodo> m = new TreeMap<>();
        for (String k : p.stringPropertyNames()) {
            if (!k.startsWith("node.")) continue;
            int id;
            try {
                id = Integer.parseInt(k.substring(5));
            } catch (NumberFormatException e) {
                throw new IOException("clave inválida: " + k);
            }
            String[] t = p.getProperty(k).trim().split(":", -1);
            if (t.length != 4 || t[0].isEmpty()) {
                throw new IOException(k + " debe ser host:puertoClientes:puertoConsenso:puertoArchivos");
            }
            try {
                m.put(id, new Nodo(id, t[0], Integer.parseInt(t[1]), Integer.parseInt(t[2]), Integer.parseInt(t[3])));
            } catch (NumberFormatException e) {
                throw new IOException(k + ": puerto inválido");
            }
        }
        if (m.isEmpty()) throw new IOException("no hay nodos (node.<id>=host:clientes:consenso:archivos) en " + archivo);
        return new ArrayList<>(m.values());
    }

    /** {@code host:puerto,host:puerto}; el id es la posición (desde 1). */
    public static List<Nodo> deLista(String texto) throws IOException {
        List<Nodo> v = new ArrayList<>();
        int id = 1;
        for (String s : texto.split(",")) {
            String t = s.trim();
            if (t.isEmpty()) continue;
            int i = t.lastIndexOf(':');
            if (i <= 0) throw new IOException("se esperaba host:puerto: " + t);
            try {
                v.add(new Nodo(id++, t.substring(0, i), Integer.parseInt(t.substring(i + 1)), 0, 0));
            } catch (NumberFormatException e) {
                throw new IOException("puerto inválido: " + t);
            }
        }
        if (v.isEmpty()) throw new IOException("lista de nodos vacía");
        return v;
    }
}
