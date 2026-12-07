package mainserver.wire;

/** Tramas de Raft, rango 0x40-0x4F (docs/raft.md §3). Solo los números. */
public final class RaftType {
    private RaftType() {}

    public static final int FIRST = 0x40, LAST = 0x4F;

    public static final int REQUEST_VOTE = 0x40;
    public static final int REQUEST_VOTE_RESP = 0x41;
    public static final int APPEND_ENTRIES = 0x42;
    public static final int APPEND_ENTRIES_RESP = 0x43;
}
