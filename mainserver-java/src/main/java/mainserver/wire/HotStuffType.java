package mainserver.wire;

/** Tramas de HotStuff, rango 0xE0-0xEF (docs/hotstuff.md §4). Solo los números. */
public final class HotStuffType {
    private HotStuffType() {}

    public static final int FIRST = 0xE0, LAST = 0xEF;

    public static final int NEW_VIEW = 0xE0;
    public static final int PREPARE = 0xE1;
    public static final int PRE_COMMIT = 0xE2;
    public static final int COMMIT = 0xE3;
    public static final int DECIDE = 0xE4;
    public static final int VOTE = 0xE5;
    public static final int TX = 0xE6;
    public static final int SYNC_REQ = 0xE7;
    public static final int SYNC_RESP = 0xE8;
}
