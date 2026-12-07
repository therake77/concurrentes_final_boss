package mainserver.wire;

/** Saludo entre nodos, rango 0x80-0x8F (docs/protocolo-cable.md §8). Solo los números. */
public final class HelloType {
    private HelloType() {}

    public static final int FIRST = 0x80, LAST = 0x8F;

    public static final int NODE_HELLO = 0x80;
    public static final int NODE_REJECT = 0x81;

    /** Motivos de NODE_REJECT. */
    public static final int REJECT_ALGORITHM = 1, REJECT_VERSION = 2, REJECT_RUN = 3;
}
