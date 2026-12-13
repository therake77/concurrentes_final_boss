package mainserver.hotstuff;

import mainserver.wire.WireWriter;
import java.util.List;

/** Cargas de las tramas de HotStuff (docs/hotstuff.md §4). La decodificación la hace el motor con {@code In}. */
public final class Mensajes {
    private Mensajes() {}

    /** {@code NEW_VIEW}: {@code u64 vista | QC prepareQC | u32 n | n × bytes bloque} (los no decididos del emisor). */
    public static byte[] newView(long vista, Qc prepareQc, List<byte[]> bloques) {
        WireWriter w = new WireWriter().u64(vista);
        prepareQc.write(w);
        w.u32(bloques.size());
        for (byte[] b : bloques) w.bytes(b);
        return w.toBytes();
    }

    /** {@code PREPARE}: {@code u64 vista | u32 n | n × bytes ancestro | bytes bloque}. */
    public static byte[] prepare(long vista, List<byte[]> ancestros, byte[] bloque) {
        WireWriter w = new WireWriter().u64(vista).u32(ancestros.size());
        for (byte[] b : ancestros) w.bytes(b);
        return w.bytes(bloque).toBytes();
    }

    /** {@code PRE_COMMIT}, {@code COMMIT} y {@code DECIDE}: {@code u64 vista | QC}. */
    public static byte[] conQc(long vista, Qc qc) {
        WireWriter w = new WireWriter().u64(vista);
        qc.write(w);
        return w.toBytes();
    }

    /** {@code VOTE}: {@code u64 vista | u8 fase | sha idBloque}. */
    public static byte[] vote(long vista, int fase, byte[] id) {
        return new WireWriter().u64(vista).u8(fase).bytes(id).toBytes();
    }

    /** {@code TX}: {@code bytes entrada}. */
    public static byte[] tx(byte[] entrada) {
        return new WireWriter().bytes(entrada).toBytes();
    }

    /** {@code SYNC_REQ}: {@code u64 desdeAltura}. */
    public static byte[] syncReq(long desdeAltura) {
        return new WireWriter().u64(desdeAltura).toBytes();
    }

    /** {@code SYNC_RESP}: {@code u64 vista | u64 desdeAltura | u32 n | n × bytes bloque} (decididos, en orden). */
    public static byte[] syncResp(long vista, long desdeAltura, List<byte[]> bloques) {
        WireWriter w = new WireWriter().u64(vista).u64(desdeAltura).u32(bloques.size());
        for (byte[] b : bloques) w.bytes(b);
        return w.toBytes();
    }
}
