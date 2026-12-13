package vigia.nucleo;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A qué instancia mandar una escritura: la actual mientras responda, la que indique un {@code REDIRECT}, o la
 * siguiente de la lista. La usa un solo hilo.
 */
final class Rutas {
    private final List<Direccion> instancias;
    private final Set<Integer> redirigidas = new HashSet<>();
    private int posicion;
    private Direccion dirigida;

    Rutas(List<Direccion> instancias) {
        if (instancias.isEmpty()) throw new IllegalArgumentException("no hay instancias");
        this.instancias = instancias;
    }

    Direccion actual() {
        return dirigida != null ? dirigida : instancias.get(posicion);
    }

    /** La actual no sirvió: pasa a la siguiente. */
    void siguiente() {
        if (dirigida != null) dirigida = null;
        else posicion = (posicion + 1) % instancias.size();
    }

    /**
     * Primero se prueba la dirección escrita por el usuario para ese nodo; si otra redirección vuelve a señalarlo, la
     * que anuncia el clúster.
     */
    void redirigir(Mensajes.Redireccion r) {
        Direccion mia = null;
        for (Direccion d : instancias) if (d.id == r.idNodo) mia = d;
        if (mia != null && redirigidas.add(r.idNodo)) {
            dirigida = mia;
        } else {
            redirigidas.remove(r.idNodo);
            dirigida = new Direccion(r.idNodo, r.host, r.puertoClientes, mia == null ? 0 : mia.puertoArchivos);
        }
    }
}
