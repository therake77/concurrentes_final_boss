package mainserver.hotstuff;

import mainserver.consensus.CommitListener;
import mainserver.consensus.ConsensusEngine;
import mainserver.consensus.DurableOutbox;
import mainserver.consensus.EngineContext;
import mainserver.consensus.EngineState;
import mainserver.consensus.EventLoop;
import mainserver.consensus.Role;
import mainserver.node.Hashes;
import mainserver.node.Hex;
import mainserver.node.In;
import mainserver.node.Wal;
import mainserver.wire.Frame;
import mainserver.wire.HotStuffType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;

/**
 * HotStuff básico según docs/hotstuff.md (Yin, Malkhi, Reiter, Gueta y Abraham, 2019, algoritmo 2): tres fases de
 * votación con certificados de quórum ({@link Qc}) y un líder por vista que rota ({@code ids[vista mod n]}). Sin
 * firmas (un QC es la lista de ids de los votantes) y sin tolerancia a nodos bizantinos (D-22).
 *
 * <p><b>Hilos.</b> (1) {@code hotstuff}: el {@link EventLoop}, que ejecuta <i>todo</i> lo que toca el estado del motor
 * (tramas, propuestas, plazos, avisos de durabilidad); (2) los lectores de red de {@code PeerNetwork}, que solo llaman
 * a {@link #onPeerFrame} y {@link #propose} y estos encolan; (3) el escritor del WAL ({@code wal-escritor}), que al
 * terminar un {@code fsync} encola el aviso al bucle; (4) el aplicador del núcleo, que recibe {@code onCommit} desde el
 * hilo {@code hotstuff}, en orden y sin huecos. <b>Candados:</b> ninguno. El estado es de un solo hilo; lo único
 * compartido es {@link #state()}, una instantánea {@code volatile} inmutable. Las tramas que dependen de un registro
 * del WAL salen después de su {@code fsync} ({@link DurableOutbox}).
 */
public final class HotStuffEngine implements ConsensusEngine {
    // Registros del WAL (hotstuff.md §7)
    static final int REG_BLOQUE = 1, REG_QC_PREPARE = 2, REG_QC_BLOQUEO = 3, REG_DECIDIDO = 4;
    static final int MAX_PAYLOAD = 1_048_000;
    static final String ZERO = Hex.of(Qc.ZERO_ID);
    private static final int OK = 0, MISSING = 1, CONFLICT = 2;

    /** Trama de la vista actual dirigida a un par, para reenviarla si se cae y se restablece la conexión. */
    private record Out(int peer, int type, byte[] payload) {}

    private final EngineContext ctx;
    private final int self;
    private final int q, d;
    private final Set<Integer> idSet = new HashSet<>();
    private final long tBase, tDelta, catchupInterval, blockMaxBytes, syncMaxBytes;
    private final EventLoop loop;
    private final DurableOutbox out;

    // Árbol de bloques: decididos (lista por altura e índice por id) y no decididos conectados a la punta decidida
    private final List<Bloque> decided = new ArrayList<>();
    private final Map<String, Bloque> decidedById = new HashMap<>();
    private final Map<String, Bloque> pending = new HashMap<>();
    private String tipId = ZERO;
    private int deliveredBlocks;
    private long applied;

    // Seguridad (persistente)
    private Qc prepareQc = Qc.GENESIS, lockedQc = Qc.GENESIS;
    private long startView = 1;

    // Vista actual
    private long view, round;
    private int fase;                       // última fase en la que este nodo votó en la vista: 0..3
    private Bloque viewBlock;               // propuesta aceptada en la vista
    private boolean proposed;               // (líder) ya envió PREPARE
    private final List<Set<Integer>> votes = new ArrayList<>();
    private final boolean[] qcFormed = new boolean[4];
    private final List<Out> viewOut = new ArrayList<>();
    /** NEW_VIEW recibidos (y el propio) por vista, solo de las vistas que lidera este nodo. */
    private final TreeMap<Long, Map<Integer, Qc>> newViews = new TreeMap<>();
    /** Mayor vista que cada par dio a entender que alcanzó (§6.2). */
    private final Map<Integer, Long> maxTarget = new HashMap<>();
    private ScheduledFuture<?> timer;

    // Entradas por ordenar (en orden de llegada, sin repetir; clave: SHA-256) y quienes esperan su índice
    private final LinkedHashMap<String, byte[]> mempool = new LinkedHashMap<>();
    private final Map<String, List<CompletableFuture<Long>>> proposals = new HashMap<>();

    // Puesta al día (§8)
    private final TreeMap<Long, Map<Integer, byte[]>> catchup = new TreeMap<>();
    private long lastSync;
    private boolean syncScheduled;

    private boolean active;
    private CommitListener listener;
    private volatile EngineState snapshot;

    public HotStuffEngine(EngineContext ctx) {
        this.ctx = ctx;
        this.self = ctx.selfId;
        this.q = 2 * ctx.n() / 3 + 1;
        this.d = ctx.n() / 3 + 1;
        for (int id : ctx.ids) idSet.add(id);
        this.tBase = ctx.getLong("hotstuff.timeout.view", 1000);
        this.tDelta = ctx.getLong("hotstuff.timeout.view.delta", 500);
        this.catchupInterval = ctx.getLong("hotstuff.catchup.interval", 500);
        this.blockMaxBytes = ctx.getLong("hotstuff.block.maxBytes", 262144);
        this.syncMaxBytes = ctx.getLong("hotstuff.sync.maxBytes", 524288);
        for (int i = 0; i < 4; i++) votes.add(new HashSet<>());
        this.loop = new EventLoop("hotstuff", ctx.log);
        this.out = new DurableOutbox(loop);
        publish();
    }

    private int leader(long v) {
        return ctx.ids[(int) Long.remainderUnsigned(v, ctx.n())];
    }

    private long decidedHeight() {
        return decided.size();
    }

    private static String hash(byte[] e) {
        return Hex.of(Hashes.sha256(e));
    }

    // ------------------------------------------------------------------ arranque (§7.3)

    @Override
    public void start(CommitListener listener) throws IOException {
        this.listener = listener;
        Map<String, Bloque> stored = new HashMap<>();
        long maxView = 0;
        for (Wal.Record rec : ctx.wal.records()) {
            In in = new In(rec.payload);
            switch (rec.type) {
                case REG_BLOQUE: {
                    Bloque b = Bloque.decodificar(in.bytes());
                    in.end();
                    stored.put(b.idHex, b);
                    maxView = Math.max(maxView, b.vista);
                    break;
                }
                case REG_QC_PREPARE: {
                    Qc c = Qc.read(in);
                    in.end();
                    if (c.vista >= prepareQc.vista) prepareQc = c;
                    maxView = Math.max(maxView, c.vista);
                    break;
                }
                case REG_QC_BLOQUEO: {
                    Qc c = Qc.read(in);
                    in.end();
                    if (c.vista >= lockedQc.vista) lockedQc = c;
                    maxView = Math.max(maxView, c.vista);
                    break;
                }
                case REG_DECIDIDO: {
                    long h = in.u64();
                    byte[] id = in.bytes();
                    in.end();
                    Bloque b = stored.get(Hex.of(id));
                    if (b == null || h != decidedHeight() + 1 || !b.padreHex.equals(tipId))
                        throw new IOException("DECIDIDO inconsistente de la altura " + h + " en el WAL de HotStuff");
                    addDecided(b);
                    break;
                }
                default:
                    throw new IOException("registro de tipo desconocido en el WAL de HotStuff: " + rec.type);
            }
        }
        // Los no decididos que siguen conectados a la punta quedan en el árbol (§7.3).
        List<Bloque> rest = new ArrayList<>();
        for (Bloque b : stored.values()) if (!decidedById.containsKey(b.idHex)) rest.add(b);
        rest.sort(Comparator.comparingLong((Bloque b) -> b.altura));
        for (Bloque b : rest) pending.put(b.idHex, b);
        prune();
        startView = maxView + 1;
        deliver();
        publish();
    }

    @Override
    public void activate() {
        loop.execute(() -> {
            active = true;
            enterView(startView, false);
            requestSync(true);
            publish();
        });
    }

    /** Solo para pruebas: termina cuando el bucle ya ejecutó todo lo encolado antes. */
    public CompletableFuture<Void> barrier() {
        CompletableFuture<Void> f = new CompletableFuture<>();
        loop.execute(() -> f.complete(null));
        return f;
    }

    // ------------------------------------------------------------------ clientes (§9)

    @Override
    public CompletableFuture<Long> propose(byte[] entry) {
        CompletableFuture<Long> f = new CompletableFuture<>();
        loop.execute(() -> {
            if (entry.length < 1 || entry.length > Bloque.MAX_ENTRY) {
                f.completeExceptionally(new IllegalArgumentException("la entrada debe medir de 1 a 1000000 bytes"));
                return;
            }
            String h = hash(entry);
            proposals.computeIfAbsent(h, k -> new ArrayList<>()).add(f);
            mempool.putIfAbsent(h, entry);
            byte[] tx = Mensajes.tx(entry);
            out.emit(() -> ctx.peers.broadcast(ctx.ids, self, HotStuffType.TX, tx));
            onWork();
            publish();
        });
        return f;
    }

    @Override
    public int clientLeaderHint() {
        return 0;                                               // §9: cualquier nodo acepta; no hay líder fijo
    }

    private void onWork() {
        if (!active) return;
        if (timer == null) armTimer();
        tryPropose();
    }

    // ------------------------------------------------------------------ tramas (§4)

    @Override
    public void onPeerFrame(int peer, Frame f, Reply reply) {
        loop.execute(() -> {
            if (!active) return;
            try {
                In in = new In(f.payload);
                switch (f.type) {
                    case HotStuffType.NEW_VIEW: {
                        long w = in.u64();
                        Qc qc = Qc.read(in);
                        long n = in.u32();
                        List<byte[]> raws = new ArrayList<>();
                        for (long k = 0; k < n; k++) raws.add(in.bytes());
                        in.end();
                        seen(peer, w);
                        onNewView(peer, w, qc, raws);
                        break;
                    }
                    case HotStuffType.PREPARE: {
                        long w = in.u64();
                        long n = in.u32();
                        List<Bloque> anc = new ArrayList<>();
                        for (long k = 0; k < n; k++) anc.add(Bloque.decodificar(in.bytes()));
                        Bloque b = Bloque.decodificar(in.bytes());
                        in.end();
                        seen(peer, w);
                        acceptPrepare(peer, w, anc, b);
                        break;
                    }
                    case HotStuffType.PRE_COMMIT:
                    case HotStuffType.COMMIT:
                    case HotStuffType.DECIDE: {
                        long w = in.u64();
                        Qc qc = Qc.read(in);
                        in.end();
                        seen(peer, w);
                        if (f.type == HotStuffType.PRE_COMMIT) onPreCommit(peer, w, qc);
                        else if (f.type == HotStuffType.COMMIT) onCommitMsg(peer, w, qc);
                        else onDecide(peer, w, qc);
                        break;
                    }
                    case HotStuffType.VOTE: {
                        long w = in.u64();
                        int fs = in.u8();
                        byte[] id = in.bytes();
                        in.end();
                        if (id.length != 32) break;
                        seen(peer, w);
                        onVote(peer, w, fs, id);
                        break;
                    }
                    case HotStuffType.TX: {
                        byte[] e = in.bytes();
                        in.end();
                        if (e.length >= 1 && e.length <= Bloque.MAX_ENTRY) {
                            mempool.putIfAbsent(hash(e), e);
                            onWork();
                        }
                        break;
                    }
                    case HotStuffType.SYNC_REQ:
                        onSyncReq(in.u64(), reply);
                        break;
                    case HotStuffType.SYNC_RESP: {
                        long w = in.u64();
                        long desde = in.u64();
                        long n = in.u32();
                        List<byte[]> raws = new ArrayList<>();
                        for (long k = 0; k < n; k++) raws.add(in.bytes());
                        in.end();
                        seen(peer, w);
                        onSyncResp(peer, desde, raws);
                        break;
                    }
                    default:
                        break;
                }
            } catch (In.Malformed m) {
                ctx.log.accept("hotstuff: trama mal formada del nodo " + peer + ": " + m.getMessage());
            }
            publish();
        });
    }

    @Override
    public void onPeerConnected(int peer, boolean outgoing) {
        loop.execute(() -> {
            if (!active) return;
            // §6.3: la conexión pudo perder tramas; se reenvía lo de la vista actual y se pide la puesta al día.
            if (outgoing) {
                for (Out o : viewOut) if (o.peer() == peer) out.emit(() -> ctx.peers.send(peer, o.type(), o.payload()));
            }
            requestSync(false);
        });
    }

    @Override
    public void onPeerDisconnected(int peer, boolean outgoing) {
        loop.execute(() -> maxTarget.remove(peer));
    }

    // ------------------------------------------------------------------ vistas y plazos (§6)

    private void sendView(int peer, int type, byte[] payload) {
        viewOut.add(new Out(peer, type, payload));
        out.emit(() -> ctx.peers.send(peer, type, payload));
    }

    private void broadcastView(int type, byte[] payload) {
        for (int p : ctx.ids) if (p != self) sendView(p, type, payload);
    }

    private void enterView(long w, boolean timeout) {
        view = w;
        fase = 0;
        viewBlock = null;
        proposed = false;
        for (Set<Integer> s : votes) s.clear();
        Arrays.fill(qcFormed, false);
        viewOut.clear();
        newViews.headMap(w).clear();
        int ld = leader(w);
        Qc hq = prepareQc;
        if (ld == self) newViews.computeIfAbsent(w, k -> new HashMap<>()).put(self, hq);
        byte[] nv = Mensajes.newView(w, hq, undecidedRaws());
        if (timeout) broadcastView(HotStuffType.NEW_VIEW, nv);
        else if (ld != self) sendView(ld, HotStuffType.NEW_VIEW, nv);
        ctx.log.accept("hotstuff: vista " + w + ", líder " + ld + (timeout ? " (por plazo)" : ""));
        armTimer();
        publish();
        tryPropose();
    }

    /** Los bloques no decididos que conoce este nodo, de menor a mayor altura (con tope para caber en una trama). */
    private List<byte[]> undecidedRaws() {
        List<Bloque> l = new ArrayList<>(pending.values());
        l.sort(Comparator.comparingLong((Bloque b) -> b.altura));
        List<byte[]> raws = new ArrayList<>();
        long bytes = 0;
        for (Bloque b : l) {
            if (bytes + 4 + b.raw.length > MAX_PAYLOAD - 200) break;
            raws.add(b.raw);
            bytes += 4 + b.raw.length;
        }
        return raws;
    }

    /** ¿Hay algo que ordenar o un bloque en vuelo? Sin trabajo no hay plazos (§6.1). */
    private boolean needsTimer() {
        return !mempool.isEmpty() || viewBlock != null
                || (!prepareQc.isGenesis() && pending.containsKey(prepareQc.idHex()));
    }

    private void armTimer() {
        EventLoop.cancel(timer);
        timer = null;
        if (!active || view == 0 || !needsTimer()) return;
        long w = view;
        timer = loop.schedule(() -> onTimeout(w), tBase + round * tDelta);
    }

    private void onTimeout(long w) {
        if (w != view) return;
        timer = null;
        if (!needsTimer()) return;
        round++;
        ctx.log.accept("hotstuff: plazo de la vista " + w + " (ronda " + round + ")");
        enterView(w + 1, true);
    }

    /** Anota que el par está al menos en la vista {@code w} y salta si {@code d} pares distintos van adelante (§6.2). */
    private void seen(int peer, long w) {
        if (peer == self) return;
        maxTarget.merge(peer, w, Math::max);
        if (maxTarget.size() < d) return;
        List<Long> l = new ArrayList<>(maxTarget.values());
        l.sort(Comparator.reverseOrder());
        long t = l.get(d - 1);
        if (t > view) enterView(t, false);
    }

    // ------------------------------------------------------------------ árbol de bloques

    private Bloque lookup(String idHex) {
        Bloque b = pending.get(idHex);
        return b != null ? b : decidedById.get(idHex);
    }

    /** ¿El bloque desciende de la punta decidida (o es de la cadena decidida)? */
    private int connect(Bloque x) {
        Bloque cur = x;
        for (int guard = 0; guard < 100_000_000; guard++) {
            if (cur.altura <= decidedHeight()) {
                return decided.get((int) cur.altura - 1).idHex.equals(cur.idHex) ? OK : CONFLICT;
            }
            if (cur.altura == decidedHeight() + 1) return cur.padreHex.equals(tipId) ? OK : CONFLICT;
            Bloque p = lookup(cur.padreHex);
            if (p == null) return MISSING;
            if (p.altura != cur.altura - 1) return CONFLICT;
            cur = p;
        }
        return CONFLICT;
    }

    /** Guarda un bloque conectado y lo escribe en el WAL; lo que salga después espera su {@code fsync}. */
    private void store(Bloque x) {
        pending.put(x.idHex, x);
        out.track(ctx.wal.append(REG_BLOQUE, new WireWriter().bytes(x.raw).toBytes(), true));
    }

    private void addDecided(Bloque b) {
        decided.add(b);
        decidedById.put(b.idHex, b);
        pending.remove(b.idHex);
        tipId = b.idHex;
    }

    /** Descarta los no decididos que ya no descienden de la punta decidida. */
    private void prune() {
        pending.values().removeIf(b -> connect(b) != OK);
    }

    private boolean extendsLocked(Bloque b) {
        if (lockedQc.isGenesis()) return true;
        Bloque locked = lookup(lockedQc.idHex());
        if (locked == null) return false;
        Bloque cur = b;
        while (cur != null && cur.altura > locked.altura) cur = lookup(cur.padreHex);
        return cur != null && cur.idHex.equals(locked.idHex);
    }

    private boolean validQc(Qc qc, int fs) {
        if (qc.fase != fs) return false;
        if (qc.vista == 0) return qc.isGenesis();
        if (qc.votantes.length < q) return false;
        int prev = -1;
        for (int v : qc.votantes) {
            if (v <= prev || !idSet.contains(v)) return false;
            prev = v;
        }
        return true;
    }

    // ------------------------------------------------------------------ líder (§5)

    private void onNewView(int from, long w, Qc qc, List<byte[]> raws) {
        if (w < view || leader(w) != self) return;
        if (!validQc(qc, Qc.PREPARE) || qc.vista >= w) return;
        List<Bloque> bs = new ArrayList<>();
        for (byte[] r : raws) {
            try {
                bs.add(Bloque.decodificar(r));
            } catch (In.Malformed m) {
                ctx.log.accept("hotstuff: bloque mal formado en el NEW_VIEW del nodo " + from);
                return;
            }
        }
        bs.sort(Comparator.comparingLong((Bloque b) -> b.altura));
        boolean missing = false;
        for (Bloque x : bs) {
            if (lookup(x.idHex) != null) continue;
            int c = connect(x);
            if (c == OK) store(x);
            else if (c == MISSING) missing = true;
        }
        Map<Integer, Qc> m = newViews.computeIfAbsent(w, k -> new HashMap<>());
        m.put(from, qc);
        if (missing) syncSoon();
        if (w > view) {
            int foreign = m.size() - (m.containsKey(self) ? 1 : 0);
            if (foreign >= q - 1) enterView(w, false);       // §6.2: q − 1 ajenos y yo forman el quórum
        } else {
            tryPropose();
        }
    }

    /** El líder de la vista, con q NEW_VIEW y algo que ordenar, arma el bloque que extiende al highQC (§5.1). */
    private void tryPropose() {
        if (!active || view == 0 || leader(view) != self || proposed) return;
        Map<Integer, Qc> nv = newViews.get(view);
        if (nv == null || nv.size() < q) return;
        Qc high = null;
        for (Qc c : nv.values()) if (high == null || c.vista > high.vista) high = c;
        Bloque parent = null;
        long ph = 0;
        byte[] pid = Qc.ZERO_ID;
        if (high.isGenesis()) {
            if (decidedHeight() != 0) return;                   // highQC más viejo que lo decidido: esperar
        } else {
            parent = lookup(high.idHex());
            if (parent == null) {
                syncSoon();
                return;
            }
            if (parent.altura < decidedHeight()) return;
            int c = connect(parent);
            if (c != OK) {
                if (c == MISSING) syncSoon();
                return;
            }
            ph = parent.altura;
            pid = parent.id;
        }
        // Cola de no decididos entre la punta decidida y el padre (se envía como «ancestros»)
        LinkedList<Bloque> chain = new LinkedList<>();
        for (Bloque cur = parent; cur != null && cur.altura > decidedHeight(); cur = lookup(cur.padreHex))
            chain.addFirst(cur);
        Set<String> exclude = new HashSet<>();
        long chainBytes = 0;
        for (Bloque c : chain) {
            for (byte[] e : c.entradas) exclude.add(hash(e));
            chainBytes += 4 + c.raw.length;
        }
        long budget = Math.min(blockMaxBytes, MAX_PAYLOAD - 16 - chainBytes - 200);
        List<byte[]> take = new ArrayList<>();
        long bytes = 0;
        for (Map.Entry<String, byte[]> me : mempool.entrySet()) {
            if (exclude.contains(me.getKey())) continue;
            byte[] e = me.getValue();
            long add = 4 + e.length;
            boolean alone = take.isEmpty() && chain.isEmpty() && add <= Bloque.MAX_BLOCK - 200;
            if (bytes + add > budget && !alone) break;
            take.add(e);
            bytes += add;
        }
        if (take.isEmpty() && chain.isEmpty()) return;          // nada que ordenar
        Bloque blk = Bloque.crear(ph + 1, pid, view, high, take);
        proposed = true;
        acceptPrepare(self, view, new ArrayList<>(chain), blk);  // el líder también vota (y guarda) su propuesta
        if (viewBlock != blk) {
            ctx.log.accept("hotstuff: el líder no pudo aceptar su propia propuesta " + blk);
            return;
        }
        List<byte[]> anc = new ArrayList<>();
        for (Bloque c : chain) anc.add(c.raw);
        broadcastView(HotStuffType.PREPARE, Mensajes.prepare(view, anc, blk.raw));
    }

    private void onVote(int from, long w, int fs, byte[] id) {
        if (leader(w) != self || w != view || viewBlock == null || fs < 1 || fs > 3) return;
        if (!Arrays.equals(id, viewBlock.id)) return;
        votes.get(fs).add(from);
        if (votes.get(fs).size() < q || qcFormed[fs]) return;
        qcFormed[fs] = true;
        int[] vs = votes.get(fs).stream().mapToInt(Integer::intValue).sorted().toArray();
        Qc qc = new Qc(fs, w, viewBlock.id, vs);
        byte[] p = Mensajes.conQc(w, qc);
        armTimer();
        if (fs == Qc.PREPARE) {
            broadcastView(HotStuffType.PRE_COMMIT, p);
            onPreCommit(self, w, qc);
        } else if (fs == Qc.PRE_COMMIT) {
            broadcastView(HotStuffType.COMMIT, p);
            onCommitMsg(self, w, qc);
        } else {
            broadcastView(HotStuffType.DECIDE, p);
            onDecide(self, w, qc);
        }
    }

    // ------------------------------------------------------------------ réplica (§5.2)

    private void acceptPrepare(int from, long w, List<Bloque> anc, Bloque b) {
        if (from != leader(w) || w < view) return;
        Qc justify = b.justify;
        if (b.vista != w || !validQc(justify, Qc.PREPARE) || justify.vista >= w) return;
        List<Bloque> all = new ArrayList<>(anc);
        all.add(b);
        for (int i = 1; i < all.size(); i++) {
            if (!all.get(i).padreHex.equals(all.get(i - 1).idHex) || all.get(i).altura != all.get(i - 1).altura + 1) return;
        }
        if (w > view) enterView(w, false);                      // §6.2: se sigue al líder de una vista mayor
        if (fase >= 1) return;                                  // ya votó prepare en esta vista (reenvío)
        for (Bloque x : all) {
            if (lookup(x.idHex) != null) continue;
            int c = connect(x);
            if (c == MISSING) {
                requestSync(false);                             // atrasado: sin el árbol no puede validar
                return;
            }
            if (c == CONFLICT) {
                ctx.log.accept("hotstuff: propuesta que no descendía de lo decidido: " + x);
                return;
            }
            store(x);
        }
        if (!(extendsLocked(b) || justify.vista > lockedQc.vista)) {   // safeNode (§5.3)
            ctx.log.accept("hotstuff: rechazo " + b + ": no extiende al bloqueo " + lockedQc + " ni su QC es más nuevo");
            return;
        }
        fase = 1;
        viewBlock = b;
        sendVote(Qc.PREPARE, w, b.id);
        armTimer();
    }

    private void onPreCommit(int from, long w, Qc qc) {
        if (from != leader(w) || w < view || !validQc(qc, Qc.PREPARE) || qc.vista != w) return;
        if (w > view) enterView(w, false);
        if (fase >= 2) return;
        if (qc.vista > prepareQc.vista) {
            prepareQc = qc;
            out.track(ctx.wal.append(REG_QC_PREPARE, qc.encode(), true));
        }
        fase = 2;
        sendVote(Qc.PRE_COMMIT, w, qc.id);
        armTimer();
    }

    private void onCommitMsg(int from, long w, Qc qc) {
        if (from != leader(w) || w < view || !validQc(qc, Qc.PRE_COMMIT) || qc.vista != w) return;
        if (w > view) enterView(w, false);
        if (fase >= 3) return;
        if (qc.vista > lockedQc.vista) {
            lockedQc = qc;
            out.track(ctx.wal.append(REG_QC_BLOQUEO, qc.encode(), true));
        }
        fase = 3;
        sendVote(Qc.COMMIT, w, qc.id);
        armTimer();
    }

    private void onDecide(int from, long w, Qc qc) {
        if (from != leader(w) || !validQc(qc, Qc.COMMIT) || qc.vista != w) return;
        Bloque b = lookup(qc.idHex());
        if (b == null || connect(b) != OK) {
            requestSync(false);                                 // se perdió la propuesta: se aprende por la puesta al día
            return;
        }
        boolean fresh = decideUpTo(b);
        if (w >= view) {
            round = 0;
            enterView(w + 1, false);
        } else if (fresh) {
            round = 0;
            armTimer();
            tryPropose();
        }
    }

    private void sendVote(int fs, long w, byte[] id) {
        int ld = leader(w);
        if (ld == self) {
            onVote(self, w, fs, id);
        } else {
            sendView(ld, HotStuffType.VOTE, Mensajes.vote(w, fs, id));
        }
    }

    // ------------------------------------------------------------------ decidir (§5.4)

    /** Decide {@code b} y sus ancestros no decididos, en orden. Devuelve {@code false} si ya estaba decidido. */
    private boolean decideUpTo(Bloque b) {
        if (b.altura <= decidedHeight()) return false;
        LinkedList<Bloque> chain = new LinkedList<>();
        for (Bloque cur = b; cur != null && cur.altura > decidedHeight(); cur = lookup(cur.padreHex))
            chain.addFirst(cur);
        for (Bloque x : chain) decideOne(x);
        deliver();
        prune();
        return true;
    }

    private void decideOne(Bloque x) {
        addDecided(x);
        // DECIDIDO no bloquea nada: la decisión ya es definitiva en el clúster; si se pierde, se vuelve a aprender (§7.2)
        ctx.wal.append(REG_DECIDIDO, new WireWriter().u64(x.altura).bytes(x.id).toBytes(), false);
    }

    private void deliver() {
        while (deliveredBlocks < decided.size()) {
            Bloque b = decided.get(deliveredBlocks++);
            for (byte[] e : b.entradas) {
                applied++;
                listener.onCommit(applied, e);
                String h = hash(e);
                mempool.remove(h);
                List<CompletableFuture<Long>> fs = proposals.remove(h);
                if (fs != null) for (CompletableFuture<Long> f : fs) f.complete(applied);
            }
        }
    }

    // ------------------------------------------------------------------ puesta al día (§8)

    /** SYNC_REQ(altura) a todos, no más de uno cada {@code hotstuff.catchup.interval} salvo {@code force}. */
    private void requestSync(boolean force) {
        if (!active) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastSync < catchupInterval) {
            syncSoon();
            return;
        }
        lastSync = now;
        byte[] p = Mensajes.syncReq(decidedHeight() + 1);
        out.emit(() -> ctx.peers.broadcast(ctx.ids, self, HotStuffType.SYNC_REQ, p));
    }

    private void syncSoon() {
        if (syncScheduled) return;
        syncScheduled = true;
        loop.schedule(() -> {
            syncScheduled = false;
            requestSync(false);
            publish();
        }, catchupInterval);
    }

    private void onSyncReq(long desde, Reply reply) {
        if (desde < 1 || desde > decidedHeight() + 1) return;
        List<byte[]> bl = new ArrayList<>();
        long bytes = 0;
        for (long h = desde; h <= decidedHeight(); h++) {
            byte[] r = decided.get((int) h - 1).raw;
            if (!bl.isEmpty() && bytes + 4 + r.length > syncMaxBytes) break;
            bl.add(r);
            bytes += 4 + r.length;
        }
        byte[] p = Mensajes.syncResp(view, desde, bl);
        out.emit(() -> reply.send(HotStuffType.SYNC_RESP, p));
    }

    private void onSyncResp(int peer, long desde, List<byte[]> raws) {
        for (int k = 0; k < raws.size(); k++) {
            long h = desde + k;
            if (h > decidedHeight()) catchup.computeIfAbsent(h, x -> new HashMap<>()).putIfAbsent(peer, raws.get(k));
        }
        checkCatchup();
    }

    /** Decide la altura siguiente con un bloque que {@code d} pares distintos enviaron igual (§8). */
    private void checkCatchup() {
        boolean any = false;
        while (true) {
            Map<Integer, byte[]> got = catchup.get(decidedHeight() + 1);
            if (got == null) break;
            Bloque chosen = null;
            for (byte[] r : got.values()) {
                int same = 0;
                for (byte[] c : got.values()) if (Arrays.equals(r, c)) same++;
                if (same < d) continue;
                try {
                    Bloque b = Bloque.decodificar(r);
                    if (b.altura == decidedHeight() + 1 && b.padreHex.equals(tipId)) chosen = b;
                } catch (In.Malformed m) {
                    // bloque inválido: no cuenta
                }
                break;
            }
            if (chosen == null) break;
            if (lookup(chosen.idHex) == null) store(chosen);
            decideOne(chosen);
            any = true;
        }
        catchup.headMap(decidedHeight() + 1).clear();
        if (any) {
            deliver();
            prune();
            round = 0;
            requestSync(true);                                  // por si la respuesta venía llena
            armTimer();
            tryPropose();
        }
    }

    // ------------------------------------------------------------------ estado (§11)

    private void publish() {
        long v = view;
        int ld = v == 0 ? 0 : leader(v);
        Role role = v != 0 && ld == self ? Role.LEADER : Role.FOLLOWER;
        snapshot = new EngineState(self, role, v, round, ld, applied, applied);
    }

    @Override
    public EngineState state() {
        return snapshot;
    }

    @Override
    public void close() {
        loop.close();
    }
}
