package mainserver.wire;

/**
 * Tipos de trama generales y cliente ↔ nodo (1 byte). Ver interfaces.md §1.1 y §2.
 *
 * <pre>
 * 0x01-0x0F  generales, válidas en cualquier puerto
 * 0x10-0x3F  cliente &lt;-&gt; nodo
 * 0x40-0x4F  reservado (era Raft, D-5)
 * 0x50-0x5F  VR              (VrType)
 * 0x60-0x6F  Tendermint      (TendermintType)
 * 0x70-0x7F  archivos        (FileType)
 * 0x80-0x8F  saludo          (HelloType)
 * 0x90-0xCF  IA y consola (no los usa el nodo de consenso)
 * 0xD0-0xDF  Narwhal
 * 0xE0-0xEF  HotStuff
 * </pre>
 */
public final class MessageType {
    private MessageType() {}

    // Generales (§3.1)
    public static final int ERROR = 0x01;
    public static final int PING = 0x02;
    public static final int PONG = 0x03;
    public static final int STATE_REQ = 0x04;
    public static final int STATE_RESP = 0x05;

    // Cliente <-> nodo (interfaces.md §2).
    public static final int CLIENT_HELLO = 0x10;
    public static final int CLIENT_WELCOME = 0x11;
    public static final int REDIRECT = 0x12;
    public static final int SUBMIT = 0x13;
    public static final int SUBMIT_OK = 0x14;
    public static final int EVENT = 0x15;
    public static final int HISTORY_REQ = 0x16;
    public static final int HISTORY_RESP = 0x17;
    public static final int SUBSCRIBE = 0x18;
    public static final int SUBSCRIBE_OK = 0x19;
    public static final int ENROLL = 0x1A;
    public static final int ENROLL_OK = 0x1B;
    public static final int MODEL_ACTIVATE = 0x1C;
    public static final int MODEL_ACTIVATE_OK = 0x1D;
    public static final int CATALOG_REQ = 0x1E;
    public static final int CATALOG = 0x1F;

    /** Primer tipo del rango del algoritmo (2 VR, 3 Tendermint, 4 Narwhal, 5 HotStuff), o -1. */
    public static int algorithmBase(int algorithm) {
        switch (algorithm) {
            case 2: return 0x50;
            case 3: return 0x60;
            case 4: return 0xD0;
            case 5: return 0xE0;
            default: return -1;
        }
    }

    public static boolean isClientType(int t) {
        return t >= 0x10 && t <= 0x3F;
    }

    public static boolean isGeneralType(int t) {
        return t >= ERROR && t <= 0x0F;
    }
}
