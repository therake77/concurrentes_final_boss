package mainserver.hotstuff;

import mainserver.node.Hex;
import mainserver.node.In;
import mainserver.wire.WireWriter;
import java.util.Arrays;

/**
 * Certificado de quórum (QC) de HotStuff, docs/hotstuff.md §3.2: el conjunto de ids de los nodos que votaron una fase
 * de una vista por un bloque. No lleva firmas: la identidad de cada votante es la de su conexión (saludo) y el QC lo
 * arma el líder; por eso su autenticidad solo se sostiene sin nodos bizantinos (D-22, hotstuff.md §0).
 *
 * <p>Inmutable. Formato: {@code u8 fase | u64 vista | sha idBloque | u16 n | n × u8 votante} (votantes en orden
 * estrictamente creciente).
 */
public final class Qc {
    public static final int PREPARE = 1, PRE_COMMIT = 2, COMMIT = 3;
    public static final byte[] ZERO_ID = new byte[32];

    /** QC de la vista 0 que respalda al bloque génesis (id de 32 ceros, sin votantes). */
    public static final Qc GENESIS = new Qc(PREPARE, 0, ZERO_ID, new int[0]);

    public final int fase;
    public final long vista;
    public final byte[] id;
    public final int[] votantes;

    public Qc(int fase, long vista, byte[] id, int[] votantes) {
        this.fase = fase;
        this.vista = vista;
        this.id = id.clone();
        this.votantes = votantes.clone();
    }

    public boolean isGenesis() {
        return vista == 0 && fase == PREPARE && votantes.length == 0 && Arrays.equals(id, ZERO_ID);
    }

    public String idHex() {
        return Hex.of(id);
    }

    public void write(WireWriter w) {
        w.u8(fase).u64(vista).bytes(id).u16(votantes.length);
        for (int v : votantes) w.u8(v);
    }

    public byte[] encode() {
        WireWriter w = new WireWriter();
        write(w);
        return w.toBytes();
    }

    public static Qc read(In in) throws In.Malformed {
        int fase = in.u8();
        long vista = in.u64();
        byte[] id = in.bytes();
        if (id.length != 32) throw new In.Malformed("idBloque del QC de " + id.length + " B");
        int n = in.u16();
        int[] v = new int[n];
        for (int i = 0; i < n; i++) v[i] = in.u8();
        return new Qc(fase, vista, id, v);
    }

    public static Qc decode(byte[] b) throws In.Malformed {
        In in = new In(b);
        Qc q = read(in);
        in.end();
        return q;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Qc q && q.fase == fase && q.vista == vista && Arrays.equals(q.id, id)
                && Arrays.equals(q.votantes, votantes);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * Long.hashCode(vista) + fase) + Arrays.hashCode(id);
    }

    @Override
    public String toString() {
        return "QC[fase " + fase + ", vista " + vista + ", " + idHex().substring(0, 8) + ", votantes "
                + Arrays.toString(votantes) + "]";
    }
}
