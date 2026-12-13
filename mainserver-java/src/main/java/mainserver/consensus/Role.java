package mainserver.consensus;

/** Rol del nodo; cada algoritmo usa el subconjunto que le corresponde. {@link #code} es el de {@code STATE_RESP}. */
public enum Role {
    /** Raft: seguidor. VR: réplica. Tendermint: no es el proponente de la ronda actual. */
    FOLLOWER(0),
    /** Raft: candidato en elección. */
    CANDIDATE(1),
    /** Raft: líder. VR: primario en estado normal. Tendermint: proponente de la ronda actual. */
    LEADER(2);

    public final int code;

    Role(int code) {
        this.code = code;
    }
}
