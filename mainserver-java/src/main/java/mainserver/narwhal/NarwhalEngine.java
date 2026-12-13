package mainserver.narwhal;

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
import mainserver.wire.NarwhalType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;

/**
 * Narwhal con el orden de Bullshark según docs/narwhal.md (D-5): cada nodo publica un vértice por ronda con su lote
 * de entradas y referencias a los vértices de la ronda anterior; el DAG se ordena con la regla determinista de
 * {@link Dag}. Un solo proceso por nodo: el «primario» y el «trabajador» del artículo están fundidos (el lote viaja
 * dentro del vértice). Sin firmas ni certificados (D-22: no se requiere tolerar bizantinos).
 *
 * <p><b>Hilos.</b>
 * <ul>
 *   <li>{@code narwhal} ({@link EventLoop}): único dueño de todo el estado del motor (DAG, mempool, vértices en
 *       espera, futuros, plazos). Ejecuta tramas, propuestas, plazos y avisos de durabilidad, y llama a
 *       {@link CommitListener#onCommit} en orden de índice y sin huecos. Por eso el motor <b>no tiene candados</b>.</li>
 *   <li>Hilos de red de {@code PeerNetwork}/{@code Conn} y de clientes: solo encolan en {@code narwhal}
 *       ({@link #onPeerFrame}, {@link #propose}, avisos de conexión).</li>
 *   <li>{@code wal-escritor} ({@link Wal}): único que escribe el WAL; completa los futuros de durabilidad, que a su
 *       vez solo encolan en {@code narwhal} ({@link DurableOutbox}).</li>
 *   <li>Candado: ninguno. El único dato compartido es {@code snapshot} ({@code volatile}), que lee
 *       {@link #state()} desde cualquier hilo.</li>
 * </ul>
 * Regla de oro (wal.md §5): ninguna trama sale antes de que sea durable todo vértice que se guardó antes que ella
 * ({@link DurableOutbox}); aplicar lo ordenado no espera el {@code fsync} (se puede reconstruir del DAG).
 */
public final class NarwhalEngine implements ConsensusEngine {
    // Registro del WAL (narwhal.md §7)
    static final int VERTICE = 1;
    /** Tope de bytes del lote de un vértice aunque la configuración pida más (cabe en una trama). */
    static final long HARD_BATCH = 1_000_000;
    static final int MAX_FETCH = 64;

    private final EngineContext ctx;
    private final int self;
    private final Dag dag;
    private final long anchorTimeoutMs, graceMs, syncIntervalMs, fetchIntervalMs, syncMaxBytes, batchMaxBytes;
    private final int suspectRounds, syncWindow, reincludeRounds, waitingMax;
    private final EventLoop loop;
    private final DurableOutbox out;

    private boolean active;
    private CommitListener listener;
    private long applied;
    private long myRound;
    private long lastProgress;

    /** Entradas por meter en un vértice, en orden de llegada, sin repetir (clave: SHA-256). */
    private final LinkedHashMap<String, byte[]> mempool = new LinkedHashMap<>();
    private final Map<String, List<CompletableFuture<Long>>> proposals = new HashMap<>();

    /** Vértices con padres que faltan, por (ronda, autor), y quién espera a cada padre que falta. */
    private final Map<Long, Vertex> waiting = new HashMap<>();
    private final Map<Long, List<Vertex>> children = new HashMap<>();
    private final Map<Long, Long> fetchAsked = new HashMap<>();
    /** Cuándo cada ronda juntó {@code q} vértices (para los plazos de la ronda siguiente). */
    private final Map<Long, Long> reachedQ = new HashMap<>();

    private ScheduledFuture<?> advanceTimer;
    private long advanceAt;
    private volatile EngineState snapshot;

    public NarwhalEngine(EngineContext ctx) {
        this.ctx = ctx;
        this.self = ctx.selfId;
        this.dag = new Dag(ctx.ids);
        this.anchorTimeoutMs = ctx.getLong("narwhal.anchor.timeout", 1000);
        this.graceMs = ctx.getLong("narwhal.round.grace", 20);
        this.suspectRounds = (int) ctx.getLong("narwhal.suspect.rounds", 4);
        this.batchMaxBytes = Math.min(ctx.getLong("narwhal.batch.maxBytes", 524288), HARD_BATCH);
        this.syncIntervalMs = ctx.getLong("narwhal.sync.interval", 500);
        this.syncWindow = (int) ctx.getLong("narwhal.sync.window", 16);
        this.syncMaxBytes = Math.min(ctx.getLong("narwhal.sync.maxBytes", 524288), HARD_BATCH);
        this.fetchIntervalMs = ctx.getLong("narwhal.fetch.interval", 300);
        this.reincludeRounds = (int) ctx.getLong("narwhal.reinclude.rounds", 8);
        this.waitingMax = (int) ctx.getLong("narwhal.waiting.max", 4096);
        this.loop = new EventLoop("narwhal", ctx.log);
        this.out = new DurableOutbox(loop);
        publish();
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private static long key(long round, int author) {
        return (round << 8) | author;
    }

    // ------------------------------------------------------------------ arranque (narwhal.md §7)

    @Override
    public void start(CommitListener listener) throws IOException {
        this.listener = listener;
        for (Wal.Record rec : ctx.wal.records()) {
            if (rec.type != VERTICE) throw new IOException("registro de tipo desconocido en el WAL de Narwhal: " + rec.type);
            Vertex v = Vertex.decode(rec.payload);
            String bad = dag.validate(v);
            if (bad != null) throw new IOException("vértice inválido en el WAL (" + v + "): " + bad);
            if (dag.get(v.round, v.author) != null) throw new IOException("vértice repetido en el WAL: " + v);
            if (dag.checkParents(v, null) != Dag.Parents.OK)
                throw new IOException("vértice del WAL sin sus padres: " + v);
            store(v, true);
        }
        publish();
    }

    @Override
    public void activate() {
        loop.execute(() -> {
            active = true;
            lastProgress = now();
            for (int p : ctx.ids) if (p != self) pull(p);
            pushOwn(-1);
            loop.schedule(this::housekeeping, syncIntervalMs);
            tryAdvance();
            publish();
        });
    }

    // ------------------------------------------------------------------ clientes (narwhal.md §6)

    @Override
    public CompletableFuture<Long> propose(byte[] entry) {
        CompletableFuture<Long> f = new CompletableFuture<>();
        loop.execute(() -> {
            String h = Hex.of(Hashes.sha256(entry));
            proposals.computeIfAbsent(h, k -> new ArrayList<>()).add(f);
            mempool.putIfAbsent(h, entry);
            tryAdvance();
            publish();
        });
        return f;
    }

    /** No hay líder fijo: cualquier nodo acepta entradas (narwhal.md §6). */
    @Override
    public int clientLeaderHint() {
        return 0;
    }

    // ------------------------------------------------------------------ tramas

    @Override
    public void onPeerFrame(int peer, Frame f, Reply reply) {
        loop.execute(() -> {
            if (!active) return;
            try {
                In in = new In(f.payload);
                switch (f.type) {
                    case NarwhalType.VERTEX: {
                        Vertex v = Vertex.decode(f.payload);
                        if (v.author != peer) {
                            ctx.log.accept("narwhal: el nodo " + peer + " envió un VERTEX de otro autor: " + v);
                            break;
                        }
                        ingest(v, peer);
                        break;
                    }
                    case NarwhalType.FETCH: {
                        int k = in.u16();
                        if (k > MAX_FETCH) throw new In.Malformed("FETCH de " + k);
                        List<Vertex> found = new ArrayList<>();
                        for (int i = 0; i < k; i++) {
                            long r = in.u64();
                            int a = in.u8();
                            Vertex v = dag.get(r, a);
                            if (v != null) found.add(v);
                        }
                        in.end();
                        if (!found.isEmpty()) replyVertices(reply, found, false);
                        break;
                    }
                    case NarwhalType.SYNC_REQ: {
                        long r = in.u64();
                        int a = in.u8();
                        in.end();
                        onSyncReq(r, a, reply);
                        break;
                    }
                    case NarwhalType.VERTICES:
                        onVertices(peer, in);
                        break;
                    default:
                        break;
                }
            } catch (In.Malformed m) {
                ctx.log.accept("narwhal: trama mal formada del nodo " + peer + ": " + m.getMessage());
            }
            tryAdvance();
            publish();
        });
    }

    @Override
    public void onPeerConnected(int peer, boolean outgoing) {
        loop.execute(() -> {
            if (!active) return;
            // narwhal.md §8: al restablecerse cualquier conexión se pide al par lo que falte; si es la propia, se le
            // empujan además los vértices propios recientes (pudo perder envíos mientras estaba caída).
            pull(peer);
            if (outgoing) pushOwn(peer);
        });
    }

    // ------------------------------------------------------------------ ingreso de vértices

    /** Un vértice recibido (directo o relayado por FETCH/SYNC): se descarta, espera a sus padres o se inserta. */
    private void ingest(Vertex v, int from) {
        String bad = dag.validate(v);
        if (bad != null) {
            ctx.log.accept("narwhal: vértice inválido " + v + " del nodo " + from + ": " + bad);
            return;
        }
        Vertex have = dag.get(v.round, v.author);
        if (have != null) {
            if (!Arrays.equals(have.digest, v.digest))
                ctx.log.accept("narwhal: dos vértices distintos para " + v + " (equivocación del nodo " + v.author + ")");
            return;
        }
        long k = key(v.round, v.author);
        if (waiting.containsKey(k)) return;
        List<long[]> missing = new ArrayList<>();
        Dag.Parents st = dag.checkParents(v, missing);
        if (st == Dag.Parents.MISMATCH) {
            ctx.log.accept("narwhal: " + v + " referencia a un padre con otro digest; se descarta");
            return;
        }
        if (st == Dag.Parents.MISSING) {
            if (waiting.size() >= waitingMax) {
                ctx.log.accept("narwhal: demasiados vértices en espera; se descarta " + v);
                return;
            }
            waiting.put(k, v);
            for (long[] m : missing) children.computeIfAbsent(key(m[0], (int) m[1]), x -> new ArrayList<>()).add(v);
            fetch(missing, from);
            return;
        }
        insertWithChildren(v);
    }

    /** Inserta {@code first} y, en cadena, los vértices en espera que se completan. */
    private void insertWithChildren(Vertex first) {
        ArrayDeque<Vertex> work = new ArrayDeque<>();
        work.add(first);
        while (!work.isEmpty()) {
            Vertex v = work.poll();
            if (dag.get(v.round, v.author) != null) continue;
            store(v, false);
            long k = key(v.round, v.author);
            fetchAsked.remove(k);
            List<Vertex> ws = children.remove(k);
            if (ws == null) continue;
            for (Vertex w : ws) {
                long wk = key(w.round, w.author);
                if (waiting.get(wk) == w && dag.checkParents(w, null) == Dag.Parents.OK) {
                    waiting.remove(wk);
                    work.add(w);
                }
            }
        }
    }

    /** Guarda en el WAL (salvo al releerlo) e inserta en el DAG; entrega lo que eso ordene. */
    private void store(Vertex v, boolean replay) {
        if (!replay) out.track(ctx.wal.append(VERTICE, v.raw, true));
        List<Vertex> ordered = dag.insert(v);
        if (v.author == self && v.round > myRound) myRound = v.round;
        if (!replay) {
            lastProgress = now();
            if (dag.count(v.round) == dag.q()) reachedQ.put(v.round, now());
        }
        if (!ordered.isEmpty()) {
            deliver(ordered);
            reinclude(replay);
        }
    }

    private void deliver(List<Vertex> ordered) {
        for (Vertex v : ordered) {
            for (byte[] e : v.entries) {
                applied++;
                listener.onCommit(applied, e);
                if (!proposals.isEmpty()) {
                    List<CompletableFuture<Long>> fs = proposals.remove(Hex.of(Hashes.sha256(e)));
                    if (fs != null) for (CompletableFuture<Long> f : fs) f.complete(applied);
                }
            }
        }
    }

    /** Vértices propios que llevan demasiado sin ordenarse: sus entradas vuelven a la mempool (narwhal.md §9). */
    private void reinclude(boolean replay) {
        long limit = dag.lastCommittedRound() - reincludeRounds;
        if (limit < 1) return;
        for (Vertex v : dag.abandonUpTo(limit)) {
            // Al releer el WAL solo se deja de esperar el vértice. Las entradas de un vértice propio abandonado antes
            // del reinicio no se reincluyen: la mempool es volátil y el cliente reintenta (narwhal.md §9).
            if (replay || v.author != self) continue;
            for (byte[] e : v.entries) mempool.putIfAbsent(Hex.of(Hashes.sha256(e)), e);
        }
    }

    // ------------------------------------------------------------------ avance de ronda (narwhal.md §5)

    private boolean hasWork() {
        return !mempool.isEmpty() || !dag.pending().isEmpty();
    }

    /** ¿Se sospecha de {@code a}? Ningún vértice suyo en las últimas {@code suspectRounds} rondas hasta {@code r}. */
    private boolean suspected(int a, long r) {
        if (suspectRounds <= 0 || r < suspectRounds) return false;
        for (long k = r - suspectRounds + 1; k <= r; k++) if (dag.get(k, a) != null) return false;
        return true;
    }

    /** Milisegundos que aún hay que esperar antes de crear la ronda {@code R + 1}; 0 si ya se puede. */
    private long gateDelay(long r) {
        long t = now();
        boolean missing = false;
        for (int a : ctx.ids) {
            if (a == self || dag.get(r, a) != null || suspected(a, r)) continue;
            missing = true;
        }
        if (!missing) return 0;
        boolean anchorMissing = false;
        if (Dag.isAnchorRound(r)) {
            int a = dag.anchorAuthor(r);
            anchorMissing = a != self && dag.get(r, a) == null && !suspected(a, r);
        }
        Long tq = reachedQ.get(r);
        if (tq == null) {
            tq = t;
            reachedQ.put(r, tq);
        }
        return Math.max(0, tq + (anchorMissing ? anchorTimeoutMs : graceMs) - t);
    }

    private void tryAdvance() {
        if (!active) return;
        while (true) {
            long r = dag.highQ();
            long target = r + 1;
            if (myRound >= target || !hasWork()) return;
            if (r >= 1) {
                long wait = gateDelay(r);
                if (wait > 0) {
                    scheduleAdvance(wait);
                    return;
                }
            }
            createVertex(target);
        }
    }

    private void scheduleAdvance(long delayMs) {
        long at = now() + delayMs;
        if (advanceTimer != null && !advanceTimer.isDone() && advanceAt <= at) return;
        EventLoop.cancel(advanceTimer);
        advanceAt = at;
        advanceTimer = loop.schedule(() -> {
            advanceAt = 0;
            tryAdvance();
            publish();
        }, delayMs);
    }

    private void createVertex(long round) {
        List<Vertex> parents = round == 1 ? new ArrayList<>() : dag.vertices(round - 1);
        List<byte[]> batch = new ArrayList<>();
        long bytes = 0;
        Iterator<Map.Entry<String, byte[]>> it = mempool.entrySet().iterator();
        while (it.hasNext()) {
            byte[] e = it.next().getValue();
            if (!batch.isEmpty() && bytes + 4 + e.length > batchMaxBytes) break;
            batch.add(e);
            bytes += 4 + e.length;
            it.remove();
        }
        Vertex v = Vertex.build(round, self, parents, batch);
        store(v, false);
        out.emit(() -> ctx.peers.broadcast(ctx.ids, self, NarwhalType.VERTEX, v.raw));
    }

    // ------------------------------------------------------------------ puesta al día (narwhal.md §8)

    /** Pide a {@code peer} los vértices desde unas rondas antes de la última ronda con quórum. */
    private void pull(int peer) {
        long from = Math.max(1, dag.highQ() - syncWindow);
        ctx.peers.send(peer, NarwhalType.SYNC_REQ, new WireWriter().u64(from).u8(0).toBytes());
    }

    /** Envía mis vértices de las últimas {@code syncWindow} rondas a {@code peer} (-1: a todos). */
    private void pushOwn(int peer) {
        for (long r = Math.max(1, myRound - syncWindow + 1); r <= myRound; r++) {
            Vertex v = dag.get(r, self);
            if (v == null) continue;
            if (peer < 0) out.emit(() -> ctx.peers.broadcast(ctx.ids, self, NarwhalType.VERTEX, v.raw));
            else out.emit(() -> ctx.peers.send(peer, NarwhalType.VERTEX, v.raw));
        }
    }

    private void fetch(List<long[]> missing, int peer) {
        long t = now();
        WireWriter w = new WireWriter();
        int k = 0;
        for (long[] m : missing) {
            long mk = key(m[0], (int) m[1]);
            Long last = fetchAsked.get(mk);
            if (last != null && t - last < fetchIntervalMs) continue;
            fetchAsked.put(mk, t);
            w.u64(m[0]).u8((int) m[1]);
            if (++k >= MAX_FETCH) break;
        }
        if (k == 0) return;
        ctx.peers.send(peer, NarwhalType.FETCH, new WireWriter().u16(k).raw(w.toBytes()).toBytes());
    }

    private void onSyncReq(long fromRound, int fromAuthor, Reply reply) {
        List<Vertex> page = new ArrayList<>();
        long bytes = 0;
        boolean more = false;
        for (long r = Math.max(1, fromRound); r <= dag.maxRound() && !more; r++) {
            for (Vertex v : dag.vertices(r)) {
                if (r == fromRound && v.author < fromAuthor) continue;
                if (!page.isEmpty() && bytes + 4 + v.raw.length > syncMaxBytes) {
                    more = true;
                    break;
                }
                page.add(v);
                bytes += 4 + v.raw.length;
            }
        }
        if (!page.isEmpty()) replyVertices(reply, page, more);
    }

    private void replyVertices(Reply reply, List<Vertex> vs, boolean more) {
        WireWriter w = new WireWriter().u8(more ? 1 : 0).u32(vs.size());
        for (Vertex v : vs) w.bytes(v.raw);
        byte[] p = w.toBytes();
        out.emit(() -> reply.send(NarwhalType.VERTICES, p));
    }

    private void onVertices(int peer, In in) throws In.Malformed {
        boolean more = in.u8() != 0;
        long n = in.u32();
        Vertex last = null;
        for (long k = 0; k < n; k++) {
            Vertex v = Vertex.decode(in.bytes());
            ingest(v, peer);
            last = v;
        }
        in.end();
        if (more && last != null) {
            int next = last.author + 1;
            long round = last.round;
            if (next > 255) {
                next = 0;
                round++;
            }
            ctx.peers.send(peer, NarwhalType.SYNC_REQ, new WireWriter().u64(round).u8(next).toBytes());
        }
    }

    /** Cada {@code narwhal.sync.interval}: reintenta los FETCH y, si hay trabajo sin avanzar, vuelve a sincronizar. */
    private void housekeeping() {
        try {
            if (active) {
                long t = now();
                if (hasWork() && t - lastProgress >= syncIntervalMs) {
                    lastProgress = t;
                    for (int p : ctx.ids) if (p != self) pull(p);
                    pushOwn(-1);
                }
                retryFetch(t);
                long low = dag.highQ() - 64;
                reachedQ.keySet().removeIf(r -> r < low);
                tryAdvance();
            }
        } finally {
            loop.schedule(this::housekeeping, syncIntervalMs);
            publish();
        }
    }

    private void retryFetch(long t) {
        List<long[]> again = new ArrayList<>();
        Iterator<Map.Entry<Long, List<Vertex>>> it = children.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, List<Vertex>> e = it.next();
            boolean live = false;
            for (Vertex w : e.getValue()) if (waiting.get(key(w.round, w.author)) == w) live = true;
            if (!live) {
                it.remove();
                continue;
            }
            Long last = fetchAsked.get(e.getKey());
            if (last == null || t - last >= fetchIntervalMs) {
                again.add(new long[] {e.getKey() >> 8, e.getKey() & 0xFF});
                if (again.size() >= MAX_FETCH) break;
            }
        }
        if (again.isEmpty()) return;
        WireWriter w = new WireWriter().u16(again.size());
        for (long[] m : again) {
            fetchAsked.put(key(m[0], (int) m[1]), t);
            w.u64(m[0]).u8((int) m[1]);
        }
        ctx.peers.broadcast(ctx.ids, self, NarwhalType.FETCH, w.toBytes());
    }

    // ------------------------------------------------------------------ estado (narwhal.md §10)

    private void publish() {
        long r = dag.maxRound();
        long ar = Dag.waveAnchorRound(r);
        int author = ar >= 2 ? dag.anchorAuthor(ar) : 0;
        snapshot = new EngineState(self, author == self ? Role.LEADER : Role.FOLLOWER, r, 0, author, applied, applied);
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
