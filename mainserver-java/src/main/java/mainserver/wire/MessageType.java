package mainserver.wire;

/**
 * Tipos de trama generales y cliente ↔ nodo del protocolo 2 (1 byte). Ver docs/protocolo-cable.md §3.
 *
 * <pre>
 * 0x01-0x0F  generales, válidas en cualquier puerto
 * 0x10-0x3F  cliente &lt;-&gt; nodo
 * 0x40-0x4F  Raft            (RaftType)
 * 0x50-0x5F  VR              (VrType)
 * 0x60-0x6F  Tendermint      (TendermintType)
 * 0x70-0x7F  archivos        (FileType)
 * 0x80-0x8F  saludo          (HelloType)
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

    // Cliente <-> nodo (§3.2). 0x1A-0x1D quedan libres.
    // 0x10 y 0x11 eran LOGIN y LOGIN_OK en Dog; 0x18 y 0x19, PAIR_WAIT y PAIR_RESP. Quedan sin usar hasta que se
    // defina el protocolo cliente↔MainServer (interfaces.md, rango 0x10–0x3F).
    public static final int REDIRECT = 0x12;
    public static final int SUBMIT = 0x13;
    public static final int SUBMIT_OK = 0x14;
    public static final int EVENT = 0x15;
    public static final int HISTORY_REQ = 0x16;
    public static final int HISTORY_RESP = 0x17;

    public static boolean isClientType(int t) {
        return t >= 0x10 && t <= 0x3F;
    }

    public static boolean isGeneralType(int t) {
        return t >= ERROR && t <= 0x0F;
    }
}
