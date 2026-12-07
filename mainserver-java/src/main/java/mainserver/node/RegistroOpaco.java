package mainserver.node;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import mainserver.wire.Sobre;
import mainserver.wire.WireWriter;

/**
 * Máquina de estados PROVISIONAL: un registro que guarda las entradas en orden sin interpretar su tipo ni su cuerpo.
 * Sirve para probar el consenso, el WAL, la red y el puerto de clientes mientras se congela interfaces.md §4.
 *
 * <p>Reglas, tomadas de los pasos genéricos de la máquina de estados de Dog:
 * <ol start="0">
 *   <li>Entrada vacía: {@code INTERNAL}.</li>
 *   <li>Sobre mal formado ({@link Sobre#decodificar} da null): {@code BAD_REQUEST}.</li>
 *   <li>{@code origen + seq} repetido: {@code DUPLICATE}, con el índice y el resultado de la original.</li>
 *   <li>Cualquier otra: {@code OK}. No se valida el tipo de entrada.</li>
 * </ol>
 * Los clientes ven la entrada tal cual si fue {@code OK}, y una lápida (sobre vacío de tipo 0) si no.
 *
 * <p>Nunca referencia blobs: {@link #hasChunk} devuelve {@code true} para que el almacén no borre nada como huérfano
 * hasta que la máquina real diga qué blobs nombra el log ({@code DETECTION.sha256Frame}, fotos de alta).
 *
 * <p><b>Candado:</b> el monitor de la instancia protege todos los campos.
 */
public final class RegistroOpaco implements StateMachine {
    static final byte[] LAPIDA = new Sobre(0, "", 0, new byte[0]).codificar();

    /** Clave de idempotencia: origen byte a byte (UTF-8, sin signo) y luego seq sin signo. */
    record Clave(String origen, long seq) implements Comparable<Clave> {
        @Override
        public int compareTo(Clave o) {
            int c = java.util.Arrays.compareUnsigned(origen.getBytes(StandardCharsets.UTF_8),
                    o.origen.getBytes(StandardCharsets.UTF_8));
            return c != 0 ? c : Long.compareUnsigned(seq, o.seq);
        }
    }

    private final TreeMap<Clave, long[]> idem = new TreeMap<>();
    private final TreeMap<Long, Integer> decisiones = new TreeMap<>(Long::compareUnsigned);
    private final List<byte[]> original = new ArrayList<>();
    private final List<byte[]> vista = new ArrayList<>();
    private byte[] hashHistorial = new byte[32];
    private long ultimo;

    @Override
    public synchronized Applied apply(long index, byte[] bytes) {
        if (index != ultimo + 1) {
            throw new IllegalStateException("índice " + index + " fuera de orden; esperaba " + (ultimo + 1));
        }
        Sobre s = null;
        int resultado;
        long idxOriginal = 0;
        int resOriginal = 0;
        if (bytes.length == 0) {
            resultado = INTERNAL;
        } else {
            s = Sobre.decodificar(bytes);
            if (s == null) {
                resultado = BAD_REQUEST;
            } else {
                Clave k = new Clave(s.origen(), s.seq());
                long[] previa = idem.get(k);
                if (previa != null) {
                    resultado = DUPLICATE;
                    idxOriginal = previa[0];
                    resOriginal = (int) previa[1];
                } else {
                    resultado = OK;
                    idem.put(k, new long[] {index, resultado});
                }
            }
        }
        if (resultado != OK) {
            decisiones.put(index, resultado);
        }
        ultimo = index;
        original.add(bytes);
        vista.add(resultado == OK ? bytes : LAPIDA);
        hashHistorial = Hashes.chain(hashHistorial, index, bytes);
        return new Applied(index, resultado, s, idxOriginal, resOriginal, Collections.emptyList());
    }

    @Override
    public synchronized long lastIndex() {
        return ultimo;
    }

    @Override
    public synchronized Object[] progress() {
        return new Object[] {ultimo, hashHistorial.clone()};
    }

    @Override
    public synchronized byte[] clientView(long index) {
        return vista.get((int) (index - 1));
    }

    @Override
    public synchronized byte[] originalEntry(long index) {
        return original.get((int) (index - 1));
    }

    @Override
    public boolean hasChunk(String chunkHex) {
        return true;
    }

    @Override
    public List<String> chunkIds() {
        return Collections.emptyList();
    }

    /** SHA-256 de {@code "MSREG1" ‖ u64 último ‖ u32 n ‖ (str origen, u64 seq, u64 índice, u16 resultado)… ‖ u32 m ‖ (u64 índice, u16 resultado)…}. */
    @Override
    public synchronized byte[] stateHash() {
        WireWriter w = new WireWriter();
        w.raw("MSREG1".getBytes(StandardCharsets.US_ASCII)).u64(ultimo);
        w.u32(idem.size());
        for (Map.Entry<Clave, long[]> e : idem.entrySet()) {
            w.str(e.getKey().origen()).u64(e.getKey().seq()).u64(e.getValue()[0]).u16((int) e.getValue()[1]);
        }
        w.u32(decisiones.size());
        for (Map.Entry<Long, Integer> d : decisiones.entrySet()) {
            w.u64(d.getKey()).u16(d.getValue());
        }
        return Hashes.sha256(w.toBytes());
    }
}
