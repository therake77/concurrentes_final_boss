package mainserver.hotstuff;

import mainserver.node.Hashes;
import mainserver.node.Hex;
import mainserver.node.In;
import mainserver.wire.WireWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Bloque de HotStuff, docs/hotstuff.md §3.1: un lote de entradas que extiende a un padre y lleva el QC (de la fase
 * <i>prepare</i>) que respalda al padre. El id del bloque es el SHA-256 de sus bytes. Inmutable.
 *
 * <p>Formato: {@code u64 altura | sha padre | u64 vista | QC justify | u32 n | n × bytes entrada}.
 */
public final class Bloque {
    public static final int MAX_ENTRY = 1_000_000;
    /** Tope de los bytes de un bloque, para que quepa en una trama junto con los demás campos. */
    public static final int MAX_BLOCK = 1_040_000;

    public final long altura;
    public final byte[] padre;
    public final long vista;
    public final Qc justify;
    public final List<byte[]> entradas;
    public final byte[] raw;
    public final byte[] id;
    public final String idHex;
    public final String padreHex;

    private Bloque(long altura, byte[] padre, long vista, Qc justify, List<byte[]> entradas, byte[] raw) {
        this.altura = altura;
        this.padre = padre;
        this.vista = vista;
        this.justify = justify;
        this.entradas = Collections.unmodifiableList(entradas);
        this.raw = raw;
        this.id = Hashes.sha256(raw);
        this.idHex = Hex.of(id);
        this.padreHex = Hex.of(padre);
    }

    /** Arma un bloque nuevo (el líder). */
    public static Bloque crear(long altura, byte[] padre, long vista, Qc justify, List<byte[]> entradas) {
        WireWriter w = new WireWriter().u64(altura).bytes(padre).u64(vista);
        justify.write(w);
        w.u32(entradas.size());
        for (byte[] e : entradas) w.bytes(e);
        return new Bloque(altura, padre.clone(), vista, justify, new ArrayList<>(entradas), w.toBytes());
    }

    /** Decodifica exacto (sin bytes de más). Comprueba la forma, no el árbol ni el QC. */
    public static Bloque decodificar(byte[] raw) throws In.Malformed {
        if (raw.length > MAX_BLOCK) throw new In.Malformed("bloque de " + raw.length + " B");
        In in = new In(raw);
        long altura = in.u64();
        byte[] padre = in.bytes();
        long vista = in.u64();
        Qc justify = Qc.read(in);
        long n = in.u32();
        if (padre.length != 32) throw new In.Malformed("padre de " + padre.length + " B");
        if (altura < 1 || vista < 1) throw new In.Malformed("altura o vista en cero");
        if (!Arrays.equals(justify.id, padre)) throw new In.Malformed("el QC no respalda al padre");
        List<byte[]> es = new ArrayList<>();
        for (long k = 0; k < n; k++) {
            byte[] e = in.bytes();
            if (e.length < 1 || e.length > MAX_ENTRY) throw new In.Malformed("entrada de " + e.length + " B");
            es.add(e);
        }
        in.end();
        return new Bloque(altura, padre, vista, justify, es, raw.clone());
    }

    @Override
    public String toString() {
        return "bloque[h" + altura + " v" + vista + " " + idHex.substring(0, 8) + " <- " + padreHex.substring(0, 8)
                + ", " + entradas.size() + " entradas]";
    }
}
