package mainserver.wire;

/** Tramas de Viewstamped Replication, rango 0x50-0x5F (docs/vr.md §3). Solo los números. */
public final class VrType {
    private VrType() {}

    public static final int FIRST = 0x50, LAST = 0x5F;

    public static final int PREPARE = 0x50;
    public static final int PREPARE_OK = 0x51;
    public static final int COMMIT = 0x52;
    public static final int START_VIEW_CHANGE = 0x53;
    public static final int DO_VIEW_CHANGE = 0x54;
    public static final int START_VIEW = 0x55;
    public static final int GET_STATE = 0x56;
    public static final int NEW_STATE = 0x57;
    /** Un respaldo pasa al primario una entrada que propuso el propio nodo ({@code bytes entrada}); ver {@code VrEngine#reenviar}. */
    public static final int REENVIO = 0x58;
}
