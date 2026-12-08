package mainserver.consensus;

/** Instantánea de {@link ConsensusEngine#state()}, con lo que necesita {@code STATE_RESP} (protocolo-cable.md §3.3). */
public final class EngineState {
    public final int nodeId;
    public final Role role;
    /** Término (Raft), vista (VR) o altura (Tendermint). */
    public final long term;
    /** Ronda actual (Tendermint); 0 en los demás. */
    public final long round;
    /** Id del líder, primario o proponente conocido, o 0 si no se conoce o no aplica. */
    public final int leaderId;
    /** Mayor índice que el motor sabe confirmado. */
    public final long commitIndex;
    /** Último índice del log local, confirmado o no. */
    public final long lastIndex;

    public EngineState(int nodeId, Role role, long term, long round, int leaderId, long commitIndex, long lastIndex) {
        this.nodeId = nodeId;
        this.role = role;
        this.term = term;
        this.round = round;
        this.leaderId = leaderId;
        this.commitIndex = commitIndex;
        this.lastIndex = lastIndex;
    }

    public EngineState(int nodeId, Role role, long term, int leaderId, long commitIndex) {
        this(nodeId, role, term, 0, leaderId, commitIndex, commitIndex);
    }

    @Override
    public String toString() {
        return "nodo " + nodeId + " " + role + " época " + term + " ronda " + round + " líder " + leaderId
                + " confirmado " + commitIndex + " último " + lastIndex;
    }
}
