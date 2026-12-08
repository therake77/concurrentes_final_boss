package mainserver.consensus;

/** Envío de tramas a los pares por la conexión que abrió este nodo (docs/protocolo-cable.md §8). */
public interface PeerTransport {
    /**
     * Encola la trama hacia {@code peerId} por la conexión saliente ya saludada. No bloquea.
     *
     * @return {@code false} si no hay conexión saludada con ese par (la trama se descarta)
     */
    boolean send(int peerId, int type, byte[] payload);

    /** Envía la misma trama a todos los pares (sin incluirse). */
    default void broadcast(int[] ids, int selfId, int type, byte[] payload) {
        for (int id : ids) if (id != selfId) send(id, type, payload);
    }
}
