package mainserver.node;

import mainserver.wire.WireWriter;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Tramas nodo↔nodo enviadas y recibidas por tipo desde que arrancó el proceso (protocolo-cable.md §3.3): las de los
 * algoritmos ({@code 0x50–0x6F} y {@code 0xD0–0xEF}), las de archivos entre nodos ({@code 0x74–0x77}) y las de saludo
 * ({@code 0x80–0x81}). Las de los clientes no cuentan.
 */
public final class Counters {
    private final AtomicLongArray sent = new AtomicLongArray(256);
    private final AtomicLongArray received = new AtomicLongArray(256);

    static boolean counted(int type) {
        return (type >= 0x50 && type <= 0x6F) || (type >= 0xD0 && type <= 0xEF) || (type >= 0x74 && type <= 0x77)
                || type == 0x80 || type == 0x81;
    }

    public void sent(int type) {
        if (counted(type)) sent.incrementAndGet(type);
    }

    public void received(int type) {
        if (counted(type)) received.incrementAndGet(type);
    }

    /**
     * {@code u16 n} y {@code n × (u8 tipo, u64 enviadas, u64 recibidas)}, en orden de tipo.
     * INTERPRETACIÓN #12: solo se listan los tipos con algún contador distinto de cero.
     */
    public void write(WireWriter w) {
        int n = 0;
        long[][] snap = new long[256][];
        for (int t = 0; t < 256; t++) {
            long s = sent.get(t), r = received.get(t);
            if (s != 0 || r != 0) {
                snap[t] = new long[] {s, r};
                n++;
            }
        }
        w.u16(n);
        for (int t = 0; t < 256; t++) if (snap[t] != null) w.u8(t).u64(snap[t][0]).u64(snap[t][1]);
    }
}
