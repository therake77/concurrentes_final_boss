package mainserver.consensus;

import mainserver.wire.Frame;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * Contrato común de Raft, VR y Tendermint (docs/protocolo-cable.md §10). El núcleo del nodo solo conoce esta
 * interfaz; el algoritmo se elige al arrancar con {@code --algorithm}.
 *
 * <p>Reglas:
 * <ul>
 *   <li>Las entradas son bytes opacos (docs/protocolo-cable.md §4).</li>
 *   <li>{@link CommitListener#onCommit} se llama en orden de índice, sin huecos, desde un solo hilo.</li>
 *   <li>Tras un reinicio, el motor reentrega las entradas confirmadas desde el índice 1.</li>
 *   <li>Los hilos de red solo encolan; un solo hilo escribe el WAL ({@link mainserver.node.Wal}).</li>
 * </ul>
 *
 * <p>Ciclo de vida: el núcleo construye el motor con su {@link EngineContext}, llama a {@link #start} (relee el WAL
 * y reentrega lo confirmado, sin plazos ni tramas), saluda a los pares y, al pasar a <i>activo</i>
 * (docs/protocolo-cable.md §8 paso 4), llama a {@link #activate}. Las tramas del algoritmo llegan por
 * {@link #onPeerFrame}.
 */
public interface ConsensusEngine extends AutoCloseable {

    /** Relee el WAL, reconstruye el estado y reentrega lo confirmado al listener. No envía tramas. */
    void start(CommitListener listener) throws IOException;

    /** El nodo pasó a <i>activo</i>: arrancan los plazos del algoritmo. Se llama una sola vez. */
    void activate();

    /**
     * Pide ordenar una entrada. El futuro termina con el índice asignado cuando la entrada se confirma, o falla con
     * {@link NotLeaderException} si este nodo no puede ordenar (el núcleo redirige al cliente a {@code leaderHint}).
     */
    CompletableFuture<Long> propose(byte[] entry);

    /**
     * Pasa al líder una entrada que propone el propio nodo (no un cliente), cuando {@link #propose} falló con
     * {@link NotLeaderException}. No espera el resultado: quien propone lo ve al aplicarse (la clave de idempotencia
     * evita duplicados si reintenta). Devuelve {@code false} si el algoritmo no lo necesita (cualquier nodo acepta
     * entradas) o no hay líder conocido.
     */
    default boolean reenviar(byte[] entry) {
        return false;
    }

    /** Rol, época, ronda, líder conocido, índices. No bloquea. */
    EngineState state();

    /** {@code idLíder} que se informa en {@code LOGIN_OK} (0 si no hay líder fijo, como en Tendermint). */
    default int clientLeaderHint() {
        return state().leaderId;
    }

    /**
     * Trama del rango del algoritmo recibida de un par ya saludado. {@code reply} responde por la misma conexión
     * por la que llegó (docs/protocolo-cable.md §8).
     */
    void onPeerFrame(int peerId, Frame frame, Reply reply);

    /** Se completó un saludo con {@code peerId}; {@code outgoing} indica si es la conexión que abrió este nodo. */
    default void onPeerConnected(int peerId, boolean outgoing) {}

    /** Se cayó una conexión saludada con {@code peerId}. */
    default void onPeerDisconnected(int peerId, boolean outgoing) {}

    @Override
    void close();

    /** Respuesta por la conexión por la que llegó una trama. */
    @FunctionalInterface
    interface Reply {
        void send(int type, byte[] payload);
    }
}
