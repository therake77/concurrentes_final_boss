package mainserver.wire;

/** Tramas de Narwhal, rango 0xD0-0xDF (docs/narwhal.md §4). Solo los números. */
public final class NarwhalType {
    private NarwhalType() {}

    public static final int FIRST = 0xD0, LAST = 0xDF;

    /** Un vértice recién creado por su autor, difundido a todos. */
    public static final int VERTEX = 0xD0;
    /** Pide vértices concretos por (ronda, autor): los padres que faltan. */
    public static final int FETCH = 0xD1;
    /** Pide todos los vértices desde una (ronda, autor): puesta al día. */
    public static final int SYNC_REQ = 0xD2;
    /** Respuesta a {@link #FETCH} y {@link #SYNC_REQ}: una lista de vértices. */
    public static final int VERTICES = 0xD3;
}
