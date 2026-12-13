package mainserver.consensus;

import mainserver.config.ClusterConfig;
import mainserver.node.Wal;
import java.util.function.Consumer;

/** Lo que el núcleo le da a un motor de consenso al construirlo. */
public final class EngineContext {
    /** El {@code --id} de este nodo. */
    public final int selfId;
    /** Ids de la configuración, ordenados de menor a mayor (incluye a {@code selfId}). */
    public final int[] ids;
    public final ClusterConfig config;
    /** WAL ya abierto y validado; sus registros leídos están en {@link Wal#records()}. */
    public final Wal wal;
    public final PeerTransport peers;
    /** Log de depuración (salida de error). */
    public final Consumer<String> log;

    public EngineContext(int selfId, int[] ids, ClusterConfig config, Wal wal, PeerTransport peers, Consumer<String> log) {
        this.selfId = selfId;
        this.ids = ids.clone();
        this.config = config;
        this.wal = wal;
        this.peers = peers;
        this.log = log;
    }

    public int n() {
        return ids.length;
    }

    /** Lee un plazo u otro entero de la configuración, con su valor por defecto de la especificación. */
    public long getLong(String key, long def) {
        try {
            return config.getLong(key, def);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }
}
