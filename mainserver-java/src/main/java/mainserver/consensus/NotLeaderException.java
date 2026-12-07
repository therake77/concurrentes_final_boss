package mainserver.consensus;

/** {@link ConsensusEngine#propose} fue llamado en un nodo que no puede ordenar entradas. */
public class NotLeaderException extends Exception {
    private static final long serialVersionUID = 1L;

    /** Id del líder conocido, o 0 si no se conoce. */
    public final int leaderHint;

    public NotLeaderException(int leaderHint) {
        super("no soy el líder; líder conocido: " + leaderHint);
        this.leaderHint = leaderHint;
    }
}
