package vigia.nucleo;

import java.util.ArrayList;
import java.util.List;

/** Dónde atiende una instancia de {@code MainServer}: puerto de clientes y puerto de archivos. */
public final class Direccion {
    /** Instancias de la red del laboratorio (arquitectura.md §10), una por línea. */
    public static final String RED_LABORATORIO = "192.168.50.11:7001:7201\n192.168.50.12:7002:7202\n"
            + "192.168.50.13:7003:7203\n192.168.50.14:7004:7204";
    /** Emulador de Android: {@code 10.0.2.2} es la computadora que lo corre. */
    public static final String EMULADOR = "10.0.2.2:7001:7201\n10.0.2.2:7002:7202\n"
            + "10.0.2.2:7003:7203\n10.0.2.2:7004:7204";
    private static final int MAX_INSTANCIAS = 8;

    public final int id;
    public final String host;
    public final int puertoClientes;
    public final int puertoArchivos;

    public Direccion(int id, String host, int puertoClientes, int puertoArchivos) {
        this.id = id;
        this.host = host;
        this.puertoClientes = puertoClientes;
        this.puertoArchivos = puertoArchivos;
    }

    /**
     * Una instancia por línea, {@code host:puertoClientes:puertoArchivos}; también se acepta la forma de la
     * configuración del clúster, {@code host:clientes:consenso:archivos}. El id es el número de línea.
     */
    public static List<Direccion> parsear(String texto) {
        List<Direccion> r = new ArrayList<>();
        for (String linea : texto.split("\n")) {
            String l = linea.trim();
            if (l.isEmpty()) continue;
            String[] p = l.split(":", -1);
            if (p.length != 3 && p.length != 4) {
                throw new IllegalArgumentException("«" + l + "» debe ser host:puertoClientes:puertoArchivos");
            }
            String host = p[0].trim();
            if (host.isEmpty() || host.indexOf(' ') >= 0) {
                throw new IllegalArgumentException("«" + l + "»: falta el host o tiene espacios");
            }
            r.add(new Direccion(r.size() + 1, host, puerto(l, p[1]), puerto(l, p[p.length - 1])));
        }
        if (r.isEmpty()) throw new IllegalArgumentException("Escribe al menos una instancia.");
        if (r.size() > MAX_INSTANCIAS) throw new IllegalArgumentException("Como máximo " + MAX_INSTANCIAS + " instancias.");
        return r;
    }

    private static int puerto(String linea, String s) {
        int v;
        try {
            v = Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("«" + linea + "»: puerto inválido");
        }
        if (v < 1 || v > 65535) throw new IllegalArgumentException("«" + linea + "»: puerto fuera de rango");
        return v;
    }

    /** Mismo punto de red que {@code o} (sin mirar el id). */
    public boolean mismaRed(Direccion o) {
        return host.equals(o.host) && puertoClientes == o.puertoClientes && puertoArchivos == o.puertoArchivos;
    }

    @Override
    public String toString() {
        return host + ":" + puertoClientes;
    }
}
