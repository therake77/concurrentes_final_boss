package mainserver.ia;

import java.util.List;
import mainserver.node.In;
import mainserver.wire.WireWriter;

/**
 * Cargas de {@code MainServer} ↔ {@code AIController} (interfaces.md §3). Separadas del cliente para probarlas contra
 * los ejemplos en hexadecimal del contrato. Sin estado.
 */
public final class MensajesIA {
    private MensajesIA() {}

    /** Largo de un recorte (§1): 64×64 en gris. */
    public static final int RECORTE = 4096;
    /** Componentes de un embedding. */
    public static final int DIM = 128;
    /** Recortes por {@code EMBED}. */
    public static final int MAX_EMBED = 64;

    public static byte[] hello(int idInstancia, String corrida) {
        return new WireWriter().u8(idInstancia).str(corrida).toBytes();
    }

    public record Bienvenida(String idController, int workersEmbed, int workersGrad) {}

    public static Bienvenida welcome(byte[] carga) throws In.Malformed {
        In in = new In(carga);
        Bienvenida b = new Bienvenida(in.str(), in.u16(), in.u16());
        in.end();
        return b;
    }

    public static byte[] getModel(long reqId, int tipo, byte[] sha) {
        return new WireWriter().u64(reqId).u8(tipo).bytes(sha).toBytes();
    }

    public record Parte(long reqId, int tipo, byte[] sha, long parte, long total, byte[] datos) {}

    public static Parte modelPart(byte[] carga) throws In.Malformed {
        In in = new In(carga);
        Parte p = new Parte(in.u64(), in.u8(), sha(in), in.u32(), in.u32(), in.bytes());
        in.end();
        return p;
    }

    public static byte[] embed(long reqId, byte[] sha, List<byte[]> recortes) {
        if (recortes.isEmpty() || recortes.size() > MAX_EMBED) {
            throw new IllegalArgumentException("EMBED lleva de 1 a 64 recortes: " + recortes.size());
        }
        WireWriter w = new WireWriter().u64(reqId).bytes(sha).u16(recortes.size());
        for (byte[] r : recortes) {
            if (r.length != RECORTE) throw new IllegalArgumentException("recorte de " + r.length + " bytes");
            w.bytes(r);
        }
        return w.toBytes();
    }

    public record Resultado(long reqId, byte[] sha, float[][] vectores) {}

    public static Resultado embedResult(byte[] carga) throws In.Malformed {
        In in = new In(carga);
        long reqId = in.u64();
        byte[] sha = sha(in);
        int n = in.u16();
        float[][] v = new float[n][];
        for (int i = 0; i < n; i++) {
            long k = in.u32();
            if (k != DIM) throw new In.Malformed("vector de " + k + " componentes");
            v[i] = new float[DIM];
            for (int j = 0; j < DIM; j++) v[i][j] = Float.intBitsToFloat((int) in.u32());
        }
        in.end();
        return new Resultado(reqId, sha, v);
    }

    /** {@code VERSION_NOT_LOADED} o {@code BUSY}: solo interesa el {@code reqId}, que va primero. */
    public static long reqId(byte[] carga) throws In.Malformed {
        return new In(carga).u64();
    }

    public static byte[] train(long reqId, long jobId, byte[] parametros) {
        return new WireWriter().u64(reqId).u64(jobId).bytes(parametros).toBytes();
    }

    public record Ack(long reqId, long jobId, int estado) {}

    public static Ack trainAck(byte[] carga) throws In.Malformed {
        In in = new In(carga);
        Ack a = new Ack(in.u64(), in.u64(), in.u8());
        in.end();
        return a;
    }

    public record EstadoEntrenamiento(long jobId, int estado, long epoca, long epocasTotales, float perdida,
            float exactitud) {}

    public static EstadoEntrenamiento trainStatus(byte[] carga) throws In.Malformed {
        In in = new In(carga);
        EstadoEntrenamiento e = new EstadoEntrenamiento(in.u64(), in.u8(), in.u32(), in.u32(),
                Float.intBitsToFloat((int) in.u32()), Float.intBitsToFloat((int) in.u32()));
        in.end();
        return e;
    }

    public record ModeloListo(long jobId, int tipo, byte[] sha) {}

    public static ModeloListo modelReady(byte[] carga) throws In.Malformed {
        In in = new In(carga);
        ModeloListo m = new ModeloListo(in.u64(), in.u8(), sha(in));
        in.end();
        return m;
    }

    private static byte[] sha(In in) throws In.Malformed {
        byte[] s = in.bytes();
        if (s.length != 32) throw new In.Malformed("sha de " + s.length + " bytes");
        return s;
    }
}
