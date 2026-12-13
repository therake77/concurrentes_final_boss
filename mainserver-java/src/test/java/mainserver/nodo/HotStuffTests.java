package mainserver.nodo;

import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import mainserver.config.ClusterConfig;
import mainserver.consensus.EngineContext;
import mainserver.consensus.PeerTransport;
import mainserver.consensus.Role;
import mainserver.hotstuff.Bloque;
import mainserver.hotstuff.HotStuffEngine;
import mainserver.hotstuff.Mensajes;
import mainserver.hotstuff.Qc;
import mainserver.node.In;
import mainserver.node.Wal;
import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import mainserver.wire.HotStuffType;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;

/**
 * Pruebas de HotStuff (mainserver.hotstuff): vectores de hotstuff.md §13 copiados en hexadecimal (las pruebas no
 * leen docs/), regla de seguridad (safeNode y bloqueo), cambio de vista con highQC y reinicio desde el WAL. Las
 * últimas se hacen contra el motor real con una red falsa que anota las tramas que envía.
 */
public final class HotStuffTests {
    private HotStuffTests() {}

    // hotstuff.md §13
    static final String ENTRY = "02001a616e642d31613262336334642d3137333336303030303030303000000000000000010018"
            + "496e677265736f206d616e75616c20646520707275656261";
    static final String B1 = "00000000000000010000002000000000000000000000000000000000000000000000000000000000"
            + "00000000000000000000000101000000000000000000000020000000000000000000000000000000"
            + "00000000000000000000000000000000000000000000010000003f"
            + ENTRY;
    static final String B1ID = "92c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2";
    static final String QC_GENESIS = "01000000000000000000000020" + "00".repeat(32) + "0000";
    static final String QC1 = "0100000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2"
            + "0003010203";

    static final String F_NEW_VIEW_GENESIS = "0000003ce00000000000000001" + QC_GENESIS + "00000000";
    static final String F_NEW_VIEW_QC = "000000ede000000000000000020" + "1" + "00000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2"
            + "0003010203" + "00000001" + "000000aa" + B1;
    static final String F_PREPARE = "000000bbe1000000000000000100000000" + "000000aa" + B1;
    static final String F_PRE_COMMIT = "0000003be2" + "0000000000000001" + QC1;
    static final String F_COMMIT = "0000003be3" + "0000000000000001" + "02" + QC1.substring(2);
    static final String F_DECIDE = "0000003be4" + "0000000000000001" + "03" + QC1.substring(2);
    static final String F_VOTE = "0000002ee5" + "0000000000000001" + "01" + "00000020" + B1ID;
    static final String F_TX = "00000044e6" + "0000003f" + ENTRY;
    static final String F_SYNC_REQ = "00000009e70000000000000001";
    static final String F_SYNC_RESP = "000000c3e8" + "0000000000000002" + "0000000000000001" + "00000001" + "000000aa" + B1;

    static final String WAL_HEADER = "444f47570001050100026331b005c828";
    static final String WAL_BLOQUE = "000000af01000000aa" + B1 + "ccf3bad8";
    static final String WAL_QC_PREPARE = "00000033020100000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2"
            + "0003010203a2cc505e";
    static final String WAL_QC_BLOQUEO = "00000033030200000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2"
            + "00030102033fd08f9f";
    static final String WAL_DECIDIDO = "0000002d0400000000000000010000002092c8895e4fd7e39ce6cfbcaafbf93adaacdffcf6551fb8dd6fda591b95c282f2"
            + "5e88e3b9";

    static final byte[] E = unhex(ENTRY);

    public static void run() {
        System.out.println("HotStuff (mainserver.hotstuff)");
        test("tramas de hotstuff.md §13", () -> {
            Bloque b1 = Bloque.crear(1, Qc.ZERO_ID, 1, Qc.GENESIS, List.of(E));
            eq(B1, hex(b1.raw));
            eq(B1ID, hex(b1.id));
            Qc q1 = new Qc(1, 1, b1.id, new int[] {1, 2, 3});
            Qc q2 = new Qc(2, 1, b1.id, new int[] {1, 2, 3});
            Qc q3 = new Qc(3, 1, b1.id, new int[] {1, 2, 3});
            eq(QC1, hex(q1.encode()));
            eq(QC_GENESIS, hex(Qc.GENESIS.encode()));
            eq(F_NEW_VIEW_GENESIS, hex(FrameCodec.encode(HotStuffType.NEW_VIEW, Mensajes.newView(1, Qc.GENESIS, List.of()))));
            eq(F_NEW_VIEW_QC, hex(FrameCodec.encode(HotStuffType.NEW_VIEW, Mensajes.newView(2, q1, List.of(b1.raw)))));
            eq(F_PREPARE, hex(FrameCodec.encode(HotStuffType.PREPARE, Mensajes.prepare(1, List.of(), b1.raw))));
            eq(F_PRE_COMMIT, hex(FrameCodec.encode(HotStuffType.PRE_COMMIT, Mensajes.conQc(1, q1))));
            eq(F_COMMIT, hex(FrameCodec.encode(HotStuffType.COMMIT, Mensajes.conQc(1, q2))));
            eq(F_DECIDE, hex(FrameCodec.encode(HotStuffType.DECIDE, Mensajes.conQc(1, q3))));
            eq(F_VOTE, hex(FrameCodec.encode(HotStuffType.VOTE, Mensajes.vote(1, 1, b1.id))));
            eq(F_TX, hex(FrameCodec.encode(HotStuffType.TX, Mensajes.tx(E))));
            eq(F_SYNC_REQ, hex(FrameCodec.encode(HotStuffType.SYNC_REQ, Mensajes.syncReq(1))));
            eq(F_SYNC_RESP, hex(FrameCodec.encode(HotStuffType.SYNC_RESP, Mensajes.syncResp(2, 1, List.of(b1.raw)))));
        });
        test("decodificar bloque y QC de hotstuff.md §13", () -> {
            Bloque b = Bloque.decodificar(unhex(B1));
            eq(1L, b.altura);
            eq(1L, b.vista);
            eq(B1ID, b.idHex);
            check(b.justify.isGenesis(), "el QC del bloque 1 es el génesis");
            eq(1, b.entradas.size());
            Qc q = Qc.decode(unhex(QC1));
            eq(1, q.fase);
            eq(1L, q.vista);
            eq(3, q.votantes.length);
            boolean fallo = false;
            try {
                Bloque.decodificar(unhex(B1 + "00"));
            } catch (In.Malformed m) {
                fallo = true;
            }
            check(fallo, "un bloque con bytes de más no se decodifica");
        });
        test("WAL de hotstuff.md §13", () -> {
            Bloque b1 = Bloque.crear(1, Qc.ZERO_ID, 1, Qc.GENESIS, List.of(E));
            Qc q1 = new Qc(1, 1, b1.id, new int[] {1, 2, 3});
            Qc q2 = new Qc(2, 1, b1.id, new int[] {1, 2, 3});
            eq(WAL_HEADER, hex(Wal.header(Wal.HOTSTUFF, 1, "c1")));
            eq(WAL_BLOQUE, hex(Wal.record(1, new WireWriter().bytes(b1.raw).toBytes())));
            eq(WAL_QC_PREPARE, hex(Wal.record(2, q1.encode())));
            eq(WAL_QC_BLOQUEO, hex(Wal.record(3, q2.encode())));
            eq(WAL_DECIDIDO, hex(Wal.record(4, new WireWriter().u64(1).bytes(b1.id).toBytes())));
            eq(0xE0, MessageType.algorithmBase(5));
        });
        test("seguridad: un nodo bloqueado rechaza una propuesta en conflicto salvo que su QC sea más nuevo", () -> {
            try (Rig r = new Rig(1)) {
                r.start();
                r.activate();
                lockOnB1(r);
                // Vista 2 (líder: nodo 3): bloque de la misma altura que NO extiende a B1 y justificado por el génesis.
                Bloque bc = Bloque.crear(1, Qc.ZERO_ID, 2, Qc.GENESIS, List.of(entry("c")));
                r.feed(3, HotStuffType.PREPARE, Mensajes.prepare(2, List.of(), bc.raw));
                check(!r.waitFor(() -> r.sentVote(3, 2) != null, 700), "no debe votar la propuesta en conflicto");
                // Vista 3 (líder: nodo 4): extiende a bc con un QC de la vista 2, más nuevo que el bloqueo (vista 1).
                Qc qc = new Qc(1, 2, bc.id, new int[] {2, 3, 4});
                Bloque bd = Bloque.crear(2, bc.id, 3, qc, List.of(entry("d")));
                r.feed(4, HotStuffType.PREPARE, Mensajes.prepare(3, List.of(bc.raw), bd.raw));
                check(r.waitFor(() -> r.sentVote(4, 3) != null, 5000), "debe votar si el QC de la propuesta es más nuevo");
                eq(1, r.vote(r.sentVote(4, 3)).fase);
            }
        });
        test("seguridad: una propuesta que extiende el bloqueo sí se vota", () -> {
            try (Rig r = new Rig(1)) {
                r.start();
                r.activate();
                lockOnB1(r);
                Bloque b2 = Bloque.crear(2, hexId(B1ID), 2, new Qc(1, 1, hexId(B1ID), new int[] {1, 2, 3}),
                        List.of(entry("e")));
                r.feed(3, HotStuffType.PREPARE, Mensajes.prepare(2, List.of(), b2.raw));
                check(r.waitFor(() -> r.sentVote(3, 2) != null, 5000), "extiende al bloqueo: se vota");
            }
        });
        test("cambio de vista: el nuevo líder extiende el highQC de los NEW_VIEW", () -> {
            try (Rig r = new Rig(3)) {
                r.start();
                r.activate();
                byte[] e2 = entry("nueva");
                r.eng.propose(e2);
                Bloque b1 = Bloque.crear(1, Qc.ZERO_ID, 1, Qc.GENESIS, List.of(E));
                Qc q1 = new Qc(1, 1, b1.id, new int[] {1, 2, 3});
                // Nodo 1 prepara B1 (QC de la vista 1); nodo 4 no sabe de él: el highQC es el de nodo 1.
                r.feed(1, HotStuffType.NEW_VIEW, Mensajes.newView(2, q1, List.of(b1.raw)));
                r.feed(4, HotStuffType.NEW_VIEW, Mensajes.newView(2, Qc.GENESIS, List.of()));
                check(r.waitFor(() -> r.sent(1, HotStuffType.PREPARE) != null, 5000), "el líder de la vista 2 propone");
                In in = new In(r.sent(1, HotStuffType.PREPARE));
                eq(2L, in.u64());
                eq(1L, in.u32());
                eq(hex(b1.raw), hex(in.bytes()));                       // el ancestro no decidido va en la trama
                Bloque b2 = Bloque.decodificar(in.bytes());
                eq(2L, b2.altura);
                eq(2L, b2.vista);
                eq(B1ID, b2.padreHex);
                eq(QC1, hex(b2.justify.encode()));
                eq(1, b2.entradas.size());
                eq(hex(e2), hex(b2.entradas.get(0)));                   // la entrada ya ordenada en B1 no se repite
                check(r.eng.barrier().get(5, TimeUnit.SECONDS) == null, "barrera");
                eq(2L, r.eng.state().term);
                eq(Role.LEADER, r.eng.state().role);
            }
        });
        test("reinicio: reentrega lo decidido, conserva el bloqueo y entra a una vista mayor", () -> {
            Path dir = Files.createTempDirectory("hotstuff-reinicio");
            try (Rig r = new Rig(1, dir)) {
                r.start();
                r.activate();
                Bloque b1 = Bloque.crear(1, Qc.ZERO_ID, 1, Qc.GENESIS, List.of(E));
                Qc p1 = new Qc(1, 1, b1.id, new int[] {1, 2, 3});
                Qc c1 = new Qc(2, 1, b1.id, new int[] {1, 2, 3});
                Qc d1 = new Qc(3, 1, b1.id, new int[] {1, 2, 3});
                r.feed(2, HotStuffType.PREPARE, Mensajes.prepare(1, List.of(), b1.raw));
                r.feed(2, HotStuffType.PRE_COMMIT, Mensajes.conQc(1, p1));
                r.feed(2, HotStuffType.COMMIT, Mensajes.conQc(1, c1));
                r.feed(2, HotStuffType.DECIDE, Mensajes.conQc(1, d1));
                check(r.waitFor(() -> r.committed.size() == 1, 5000), "decide B1");
                eq(hex(E), hex(r.committed.get(0)));
                // Vista 2 (líder 3): B2 prepara y se bloquea (vista 2), sin decidirse.
                Bloque b2 = Bloque.crear(2, b1.id, 2, p1, List.of(entry("dos")));
                Qc p2 = new Qc(1, 2, b2.id, new int[] {1, 3, 4});
                Qc c2 = new Qc(2, 2, b2.id, new int[] {1, 3, 4});
                r.feed(3, HotStuffType.PREPARE, Mensajes.prepare(2, List.of(), b2.raw));
                r.feed(3, HotStuffType.PRE_COMMIT, Mensajes.conQc(2, p2));
                r.feed(3, HotStuffType.COMMIT, Mensajes.conQc(2, c2));
                check(r.waitFor(() -> r.sentVote(3, 2, 3) != null, 5000), "votó commit en la vista 2");
            }
            try (Rig r = new Rig(1, dir)) {
                r.start();                                               // relee el WAL y reentrega desde el índice 1
                eq(1, r.committed.size());
                eq(hex(E), hex(r.committed.get(0)));
                eq(1L, r.eng.state().commitIndex);
                r.activate();
                check(r.eng.barrier().get(5, TimeUnit.SECONDS) == null, "barrera");
                check(r.eng.state().term >= 3, "entra a una vista mayor que la del último voto: " + r.eng.state());
                // Propuesta en conflicto con el bloqueo (B2, vista 2): extiende a B1 con un QC de la vista 1.
                Bloque b1 = Bloque.crear(1, Qc.ZERO_ID, 1, Qc.GENESIS, List.of(E));
                Qc p1 = new Qc(1, 1, b1.id, new int[] {1, 2, 3});
                Bloque bx = Bloque.crear(2, b1.id, 3, p1, List.of(entry("x")));
                r.feed(4, HotStuffType.PREPARE, Mensajes.prepare(3, List.of(), bx.raw));
                check(!r.waitFor(() -> r.sentVote(4, 3) != null, 700), "el bloqueo sobrevive al reinicio");
            }
        });
    }

    // ------------------------------------------------------------------ ayudas

    static byte[] entry(String s) {
        return new mainserver.wire.Sobre(2, "t-" + s, 1, new WireWriter().str("texto " + s).toBytes()).codificar();
    }

    static byte[] hexId(String h) {
        return unhex(h);
    }

    /** Lleva al nodo bloqueado en B1 (vista 1, líder 2): PREPARE, PRE_COMMIT y COMMIT; espera el voto de commit. */
    static void lockOnB1(Rig r) throws Exception {
        Bloque b1 = Bloque.crear(1, Qc.ZERO_ID, 1, Qc.GENESIS, List.of(E));
        r.feed(2, HotStuffType.PREPARE, Mensajes.prepare(1, List.of(), b1.raw));
        r.feed(2, HotStuffType.PRE_COMMIT, Mensajes.conQc(1, new Qc(1, 1, b1.id, new int[] {1, 2, 3})));
        r.feed(2, HotStuffType.COMMIT, Mensajes.conQc(1, new Qc(2, 1, b1.id, new int[] {1, 2, 3})));
        check(r.waitFor(() -> r.sentVote(2, 1, 3) != null, 5000), "debe votar commit en la vista 1");
    }

    /** Un motor real con WAL en disco y red falsa. */
    static final class Rig implements AutoCloseable {
        final int self;
        final Path dir;
        final Wal wal;
        final HotStuffEngine eng;
        final List<Object[]> sent = new ArrayList<>();
        final List<byte[]> committed = new ArrayList<>();

        Rig(int self) throws Exception {
            this(self, Files.createTempDirectory("hotstuff-test"));
        }

        Rig(int self, Path dir) throws Exception {
            this.self = self;
            this.dir = dir;
            Properties p = new Properties();
            for (int i = 1; i <= 4; i++) p.setProperty("node." + i, "127.0.0.1:" + (7000 + i) + ":" + (7100 + i) + ":" + (7200 + i));
            p.setProperty("hotstuff.timeout.view", "3600000");
            p.setProperty("hotstuff.timeout.view.delta", "0");
            ClusterConfig cfg = ClusterConfig.from(p);
            this.wal = Wal.open(Wal.pathFor(dir, "t", self, "hotstuff"), Wal.HOTSTUFF, self, "t", s -> {});
            PeerTransport net = (peer, type, payload) -> {
                synchronized (sent) {
                    sent.add(new Object[] {peer, type, payload});
                }
                return true;
            };
            this.eng = new HotStuffEngine(new EngineContext(self, new int[] {1, 2, 3, 4}, cfg, wal, net, s -> {}));
        }

        void start() throws Exception {
            eng.start((index, entry) -> {
                synchronized (committed) {
                    committed.add(entry);
                }
            });
        }

        void activate() throws Exception {
            eng.activate();
            eng.barrier().get(5, TimeUnit.SECONDS);
        }

        void feed(int peer, int type, byte[] payload) throws Exception {
            eng.onPeerFrame(peer, new Frame(type, payload), (t, pl) -> {});
            eng.barrier().get(5, TimeUnit.SECONDS);
        }

        boolean waitFor(BooleanSupplier c, long ms) throws Exception {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                if (c.getAsBoolean()) return true;
                Thread.sleep(20);
            }
            return c.getAsBoolean();
        }

        /** Carga de la última trama de ese tipo enviada a ese par, o null. */
        byte[] sent(int peer, int type) {
            synchronized (sent) {
                byte[] r = null;
                for (Object[] o : sent) if ((int) o[0] == peer && (int) o[1] == type) r = (byte[]) o[2];
                return r;
            }
        }

        /** Voto enviado a {@code peer} en la vista {@code vista} (cualquier fase). */
        byte[] sentVote(int peer, long vista) {
            return sentVote(peer, vista, 0);
        }

        byte[] sentVote(int peer, long vista, int fase) {
            synchronized (sent) {
                for (Object[] o : sent) {
                    if ((int) o[0] != peer || (int) o[1] != HotStuffType.VOTE) continue;
                    try {
                        In in = new In((byte[]) o[2]);
                        long w = in.u64();
                        int f = in.u8();
                        if (w == vista && (fase == 0 || f == fase)) return (byte[]) o[2];
                    } catch (In.Malformed m) {
                        throw new AssertionError(m);
                    }
                }
                return null;
            }
        }

        record Vote(long vista, int fase, byte[] id) {}

        Vote vote(byte[] payload) throws Exception {
            In in = new In(payload);
            return new Vote(in.u64(), in.u8(), in.bytes());
        }

        @Override
        public void close() {
            eng.close();
            wal.close();
        }
    }
}
