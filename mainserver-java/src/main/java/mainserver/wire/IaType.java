package mainserver.wire;

/** Tramas {@code MainServer} ↔ {@code AIController} (interfaces.md §3, {@code 0x90–0x9F}). */
public final class IaType {
    private IaType() {}

    public static final int AI_HELLO = 0x90;
    public static final int AI_WELCOME = 0x91;
    public static final int GET_MODEL = 0x92;
    public static final int MODEL_PART = 0x93;
    public static final int EMBED = 0x94;
    public static final int EMBED_RESULT = 0x95;
    public static final int VERSION_NOT_LOADED = 0x96;
    public static final int BUSY = 0x97;
    public static final int TRAIN = 0x98;
    public static final int TRAIN_ACK = 0x99;
    public static final int TRAIN_STATUS = 0x9A;
    public static final int MODEL_READY = 0x9B;
    public static final int AI_STATUS_REQ = 0x9C;
    public static final int AI_STATUS = 0x9D;
}
