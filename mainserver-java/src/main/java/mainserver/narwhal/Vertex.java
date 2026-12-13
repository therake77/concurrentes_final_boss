package mainserver.narwhal;

import mainserver.node.Hashes;
import mainserver.node.In;
import mainserver.wire.WireWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Vértice del DAG de Narwhal (docs/narwhal.md §2): el lote de entradas que un nodo publica en una ronda y las
 * referencias a los vértices de la ronda anterior.
 *
 * <pre>
 * vértice = u64 ronda | u8 autor | u16 np | np × (u8 autorPadre | sha digestPadre) | u32 ne | ne × bytes entrada
 * digest  = SHA-256(vértice)
 * </pre>
 *
 * <p>Inmutable salvo los enlaces que le pone {@link Dag} (padres resueltos, «ordenado», marca de recorrido), que solo
 * se tocan desde el hilo del motor. Sin firmas (D-22): el autor es el del par que lo envió.
 */
public final class Vertex {
    /** Una entrada mide de 1 a 1 000 000 B (igual que Tendermint). */
    public static final int MAX_ENTRY = 1_000_000;
    /** Un vértice entero cabe en una trama (1 MiB) junto con el encabezado de {@code VERTICES}. */
    public static final int MAX_BYTES = 1_048_000;

    public final long round;
    public final int author;
    private final int[] parentAuthors;
    private final byte[][] parentDigests;
    public final List<byte[]> entries;
    /** La codificación de arriba. Es la carga de {@code VERTEX} y del registro {@code VERTICE} del WAL. */
    public final byte[] raw;
    public final byte[] digest;

    // Enlaces de Dag (solo el hilo del motor).
    Vertex[] parents;
    boolean ordered;
    int mark;

    private Vertex(long round, int author, int[] parentAuthors, byte[][] parentDigests, List<byte[]> entries,
            byte[] raw) {
        this.round = round;
        this.author = author;
        this.parentAuthors = parentAuthors;
        this.parentDigests = parentDigests;
        this.entries = Collections.unmodifiableList(entries);
        this.raw = raw;
        this.digest = Hashes.sha256(raw);
    }

    /**
     * Arma un vértice. {@code parents} son los vértices de la ronda anterior que referencia, por autor creciente
     * (vacío en la ronda 1).
     */
    public static Vertex build(long round, int author, List<Vertex> parents, List<byte[]> entries) {
        int np = parents.size();
        int[] pa = new int[np];
        byte[][] pd = new byte[np][];
        WireWriter w = new WireWriter().u64(round).u8(author).u16(np);
        for (int i = 0; i < np; i++) {
            pa[i] = parents.get(i).author;
            pd[i] = parents.get(i).digest;
            w.u8(pa[i]).bytes(pd[i]);
        }
        w.u32(entries.size());
        for (byte[] e : entries) w.bytes(e);
        return new Vertex(round, author, pa, pd, new ArrayList<>(entries), w.toBytes());
    }

    /** Decodifica exacto (sin bytes de más). La validez semántica la revisa {@link Dag#validate}. */
    public static Vertex decode(byte[] raw) throws In.Malformed {
        In in = new In(raw);
        long round = in.u64();
        if (round < 1) throw new In.Malformed("ronda inválida");
        int author = in.u8();
        int np = in.u16();
        if (np > 255) throw new In.Malformed("demasiados padres");
        int[] pa = new int[np];
        byte[][] pd = new byte[np][];
        for (int i = 0; i < np; i++) {
            pa[i] = in.u8();
            pd[i] = in.bytes();
            if (pd[i].length != 32) throw new In.Malformed("digest de padre de " + pd[i].length + " B");
        }
        long ne = in.u32();
        if (ne > in.remaining() / 4) throw new In.Malformed("más entradas que bytes");
        List<byte[]> entries = new ArrayList<>((int) ne);
        for (long k = 0; k < ne; k++) entries.add(in.bytes());
        in.end();
        return new Vertex(round, author, pa, pd, entries, raw);
    }

    public int parentCount() {
        return parentAuthors.length;
    }

    public int parentAuthor(int i) {
        return parentAuthors[i];
    }

    byte[] parentDigest(int i) {
        return parentDigests[i];
    }

    /** ¿Referencia al vértice de la ronda anterior del {@code autor}? Los padres van ordenados por autor. */
    boolean hasParentAuthor(int a) {
        return java.util.Arrays.binarySearch(parentAuthors, a) >= 0;
    }

    public boolean isOrdered() {
        return ordered;
    }

    /** Bytes de entradas con su prefijo de largo (lo que ocupa el lote en el vértice). */
    public long entryBytes() {
        long b = 0;
        for (byte[] e : entries) b += 4 + e.length;
        return b;
    }

    @Override
    public String toString() {
        return "v" + round + "." + author;
    }
}
