package consola.central;

import consola.protocolo.EstadoNodo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decide quién es el líder a partir de los {@code STATE_RESP} (interfaces.md §1.2): {@code rol 2} es el primario de
 * VR, el proponente de Tendermint, el autor del ancla de Narwhal o el líder de la vista de HotStuff.
 */
public final class SelectorLider {
    private SelectorLider() {}

    /** Un nodo activo que dice ser el líder y no nombra a otro. */
    static boolean lidera(EstadoNodo e) {
        return e.activo() && e.esLider() && (e.idLider() == 0 || e.idLider() == e.idNodo());
    }

    /**
     * El id del líder, o 0 si no hay uno claro. Un único nodo que lidera gana; si hay varios (vistas distintas
     * durante una elección), gana el más nombrado por los activos; si nadie lidera, el id que nombra la mayoría.
     */
    public static int elegir(List<EstadoNodo> estados) {
        Map<Integer, Integer> votos = new HashMap<>();
        List<Integer> propios = new ArrayList<>();
        for (EstadoNodo e : estados) {
            if (!e.activo()) continue;
            if (e.idLider() != 0) votos.merge(e.idLider(), 1, Integer::sum);
            if (lidera(e)) propios.add(e.idNodo());
        }
        if (propios.size() == 1) return propios.get(0);
        int mejor = 0, mejorVotos = 0;
        for (Map.Entry<Integer, Integer> v : votos.entrySet()) {
            boolean candidato = propios.isEmpty() || propios.contains(v.getKey());
            if (candidato && v.getValue() > mejorVotos) {
                mejor = v.getKey();
                mejorVotos = v.getValue();
            }
        }
        return mejor;
    }

    /**
     * El id de un líder visible distinto de {@code excluido} (el que acaba de caer), o 0 si todavía no hay: un nodo
     * activo que dice ser el líder ({@code rol 2}) o, si ninguno lo dice, un nodo vivo al que nombra como líder la
     * mayoría de los nodos que responden. Lo segundo hace falta en Tendermint sin carga: el proponente solo es
     * {@code rol 2} durante una ronda, y en reposo todos solo conocen su {@code idLíder}.
     */
    public static int liderNuevo(List<EstadoNodo> estados, int excluido) {
        for (EstadoNodo e : estados) if (e.idNodo() != excluido && lidera(e)) return e.idNodo();
        Map<Integer, Integer> votos = new HashMap<>();
        for (EstadoNodo e : estados) if (e.activo() && e.idLider() != 0 && e.idLider() != excluido) votos.merge(e.idLider(), 1, Integer::sum);
        for (Map.Entry<Integer, Integer> v : votos.entrySet()) {
            boolean responde = false;
            for (EstadoNodo e : estados) if (e.idNodo() == v.getKey()) responde = true;
            if (responde && v.getValue() > estados.size() / 2) return v.getKey();
        }
        return 0;
    }
}
