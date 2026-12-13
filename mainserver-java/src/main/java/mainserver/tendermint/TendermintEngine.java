package mainserver.tendermint;

import mainserver.consensus.CommitListener;
import mainserver.consensus.ConsensusEngine;
import mainserver.consensus.DurableOutbox;
import mainserver.consensus.EngineContext;
import mainserver.consensus.EngineState;
import mainserver.consensus.EventLoop;
import mainserver.consensus.Role;
import mainserver.node.Hex;
import mainserver.node.In;
import mainserver.node.Hashes;
import mainserver.node.Wal;
import mainserver.wire.Frame;
import mainserver.wire.TendermintType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

/**
 * Tendermint según docs/tendermint.md (Buchman, Kwon y Milosevic, 2018, algoritmo 1), sin firmas: cada nodo envía
 * sus propios mensajes a todos y nadie retransmite los de otro. Todo el estado lo toca un solo hilo
 * ({@link EventLoop}); las tramas que dependen de un registro salen después de su {@code fsync}.
 */
public final class TendermintEngine implements ConsensusEngine {
    // Registros del WAL (tendermint.md §7)
    static final int PROPUESTA = 1, VOTO = 2, BLOQUEO = 3, DECIDIDO = 4;
    // Tipos de mensaje propio en «enviados»
    static final int T_PROPOSAL = 0, T_PREVOTE = 1, T_PRECOMMIT = 2;
    static final long NONE = -1;
    static final long UNKNOWN_ROUND = 0xFFFFFFFFL;
    static final int MAX_ENTRY = 1_000_000;
    static final int MAX_BLOCK = 1_048_000;

    enum Step { WAIT, PROPOSE, PREVOTE, PRECOMMIT }

    private final EngineContext ctx;
    private final int self;
    private final int q, d;
    private final long tPropose, tProposeDelta, tPrevote, tPrevoteDelta, tPrecommit, tPrecommitDelta;
    private final long catchupInterval, blockMaxBytes;
    private final EventLoop loop;
    private final DurableOutbox out;

    // Log: bloques decididos y sus entradas
    private final List<byte[]> decided = new ArrayList<>();
    private final List<byte[]> entries = new ArrayList<>();
    private long applied;

    // Altura actual
    private long height = 1, round;
    private Step step = Step.WAIT;
    private byte[] locked, valid;
    private long lockedRound = NONE, validRound = NONE;
    /** Mensajes propios de la altura actual: (ronda, tipo) → carga de la trama. */
    private final Map<String, byte[]> sent = new LinkedHashMap<>();
    /** Propuestas y votos recibidos, de la altura actual y la siguiente. */
    private final Map<Long, Msgs> received = new HashMap<>();
    private final Set<Long> fired34 = new HashSet<>(), fired36 = new HashSet<>(), fired47 = new HashSet<>();
    private boolean decidedHeight;

    /** Entradas por ordenar, en orden de llegada, sin repetir (clave: SHA-256). */
    private final LinkedHashMap<String, byte[]> mempool = new LinkedHashMap<>();
    private final Map<String, List<CompletableFuture<Long>>> proposals = new HashMap<>();

    // Puesta al día (§6)
    private final TreeMap<Long, Map<Integer, byte[]>> catchup = new TreeMap<>();
    private final Map<Long, Long> lastRequest = new HashMap<>();
    private boolean requestScheduled;

    private boolean active;
    private CommitListener listener;
    private volatile EngineState snapshot;

    /** Propuesta recibida del proponente de una ronda. */
    static final class Proposal {
        final long validRound;
        final byte[] block;
        final String id;

        Proposal(long validRound, byte[] block) {
            this.validRound = validRound;
            this.block = block;
            this.id = Hex.of(Hashes.sha256(block));
        }
    }

    /** Lo recibido en una altura, por ronda. Los votos son idBloque en hex, o "" para nil. */
    static final class Msgs {
        final Map<Long, Proposal> proposals = new HashMap<>();
        final Map<Long, Map<Integer, String>> prevotes = new HashMap<>();
        final Map<Long, Map<Integer, String>> precommits = new HashMap<>();

        boolean any() {
            return !proposals.isEmpty() || !prevotes.isEmpty() || !precommits.isEmpty();
        }
    }

    public TendermintEngine(EngineContext ctx) {
        this.ctx = ctx;
        this.self = ctx.selfId;
        this.q = 2 * ctx.n() / 3 + 1;
        this.d = ctx.n() / 3 + 1;
        this.tPropose = ctx.getLong("tendermint.timeout.propose", 1000);
        this.tProposeDelta = ctx.getLong("tendermint.timeout.propose.delta", 500);
        this.tPrevote = ctx.getLong("tendermint.timeout.prevote", 500);
        this.tPrevoteDelta = ctx.getLong("tendermint.timeout.prevote.delta", 250);
        this.tPrecommit = ctx.getLong("tendermint.timeout.precommit", 500);
        this.tPrecommitDelta = ctx.getLong("tendermint.timeout.precommit.delta", 250);
        this.catchupInterval = ctx.getLong("tendermint.catchup.interval", 500);
        this.blockMaxBytes = ctx.getLong("tendermint.block.maxBytes", 524288);
        this.loop = new EventLoop("tendermint", ctx.log);
        this.out = new DurableOutbox(loop);
        publish();
    }

    private int proposer(long h, long r) {
        return ctx.ids[(int) Long.remainderUnsigned(h + r, ctx.n())];
    }

    private static String key(long r, int type) {
        return r + ":" + type;
    }

    // ------------------------------------------------------------------ arranque (§9)

    @Override
    public void start(CommitListener listener) throws IOException {
        this.listener = listener;
        for (Wal.Record rec : ctx.wal.records()) {
            In in = new In(rec.payload);
            switch (rec.type) {
                case PROPUESTA: {
                    long h = in.u64();
                    long r = in.u32();
                    long vr = in.u32();
                    byte[] block = in.bytes();
                    if (h == height) sent.put(key(r, T_PROPOSAL), proposalPayload(h, r, vr, block));
                    break;
                }
                case VOTO: {
                    long h = in.u64();
                    long r = in.u32();
                    int type = in.u8();
                    byte[] id = in.bytes();
                    if (h == height && (type == T_PREVOTE || type == T_PRECOMMIT))
                        sent.put(key(r, type), votePayload(h, r, id));
                    break;
                }
                case BLOQUEO: {
                    long h = in.u64();
                    long r = in.u32();
                    byte[] block = in.bytes();
                    if (h == height) {
                        locked = block;
                        lockedRound = r;
                        valid = block;
                        validRound = r;
                    }
                    break;
                }
                case DECIDIDO: {
                    long h = in.u64();
                    in.u32();
                    byte[] block = in.bytes();
                    if (h != height) throw new IOException("DECIDIDO de la altura " + h + " estando en la " + height);
                    decided.add(block);
                    entries.addAll(blockEntries(block));
                    height++;
                    locked = null;
                    valid = null;
                    lockedRound = NONE;
                    validRound = NONE;
                    sent.clear();
                    break;
                }
                default:
                    throw new IOException("registro de tipo desconocido en el WAL de Tendermint: " + rec.type);
            }
        }
        round = 0;
        for (String k : sent.keySet()) round = Math.max(round, Long.parseLong(k.substring(0, k.indexOf(':'))));
        deliver();
        publish();
    }

    @Override
    public void activate() {
        loop.execute(() -> {
            active = true;
            requestBlocks();
            // Las conexiones saludadas antes de pasar a activo no avisaron al motor: se les reenvía «enviados» (§5.5).
            for (int p : ctx.ids) if (p != self) resendSent(p);
            if (!sent.isEmpty()) startRound(round);
            evaluate();
            publish();
        });
    }

    // ------------------------------------------------------------------ clientes (§5.1, §8)

    @Override
    public CompletableFuture<Long> propose(byte[] entry) {
        CompletableFuture<Long> f = new CompletableFuture<>();
        loop.execute(() -> {
            String h = Hex.of(Hashes.sha256(entry));
            proposals.computeIfAbsent(h, k -> new ArrayList<>()).add(f);
            mempool.putIfAbsent(h, entry);
            byte[] tx = new WireWriter().bytes(entry).toBytes();
            out.emit(() -> ctx.peers.broadcast(ctx.ids, self, TendermintType.TX, tx));
            if (active && step == Step.WAIT) startRound(0);
            evaluate();
            publish();
        });
        return f;
    }

    @Override
    public int clientLeaderHint() {
        return 0;                                               // §8: no hay líder fijo
    }

    // ------------------------------------------------------------------ tramas

    @Override
    public void onPeerFrame(int peer, Frame f, Reply reply) {
        loop.execute(() -> {
            if (!active) return;
            try {
                In in = new In(f.payload);
                switch (f.type) {
                    case TendermintType.PROPOSAL: {
                        long h = in.u64();
                        long r = in.u32();
                        long vr = in.u32();
                        byte[] block = in.bytes();
                        onProposal(peer, h, r, vr == UNKNOWN_ROUND ? NONE : vr, block);
                        break;
                    }
                    case TendermintType.PREVOTE:
                    case TendermintType.PRECOMMIT: {
                        long h = in.u64();
                        long r = in.u32();
                        byte[] id = in.bytes();
                        if (id.length != 0 && id.length != 32) break;
                        onVote(peer, f.type == TendermintType.PREVOTE ? T_PREVOTE : T_PRECOMMIT, h, r, id);
                        break;
                    }
                    case TendermintType.TX: {
                        byte[] e = in.bytes();
                        if (e.length >= 1 && e.length <= MAX_ENTRY) {
                            mempool.putIfAbsent(Hex.of(Hashes.sha256(e)), e);
                            if (step == Step.WAIT) startRound(0);
                        }
                        break;
                    }
                    case TendermintType.BLOCK_REQ:
                        onBlockReq(peer, in.u64(), reply);
                        break;
                    case TendermintType.BLOCK_RESP: {
                        long h = in.u64();
                        long n = in.u32();
                        List<byte[]> blocks = new ArrayList<>();
                        for (long k = 0; k < n; k++) blocks.add(in.bytes());
                        onBlockResp(peer, h, blocks);
                        break;
                    }
                    default:
                        break;
                }
            } catch (In.Malformed m) {
                ctx.log.accept("tendermint: trama mal formada del nodo " + peer + ": " + m.getMessage());
            }
            evaluate();
            publish();
        });
    }

    @Override
    public void onPeerConnected(int peer, boolean outgoing) {
        loop.execute(() -> {
            if (!active) return;
            // §5.5: reenvío de «enviados» por la conexión propia; §6: puesta al día con todos.
            if (outgoing) resendSent(peer);
            requestBlocks();
        });
    }

    /** ¿La trama de altura {@code h} se procesa? Las de una altura mucho mayor disparan la puesta al día (§4). */
    private boolean admit(long h) {
        if (h < height) return false;
        if (h > height + 1) {
            requestBlocks();
            return false;
        }
        return true;
    }

    private Msgs msgs(long h) {
        return received.computeIfAbsent(h, k -> new Msgs());
    }

    private void onProposal(int from, long h, long r, long vr, byte[] block) {
        if (!admit(h)) return;
        if (from != proposer(h, r)) return;
        Msgs m = msgs(h);
        Proposal prev = m.proposals.get(r);
        if (prev != null) {
            if (!Arrays.equals(prev.block, block) || prev.validRound != vr)
                ctx.log.accept("tendermint: el nodo " + from + " envió dos PROPOSAL distintas en " + h + "/" + r);
            return;
        }
        m.proposals.put(r, new Proposal(vr, block));
        if (h == height && step == Step.WAIT) startRound(0);
    }

    // INTERPRETACIÓN #10: en «espera», un mensaje de la altura actual primero despierta con EmpezarRonda(0) (§5.2) y
    // después se evalúan las reglas, incluida la línea 55 (salto de ronda) en la misma pasada.
    private void onVote(int from, int type, long h, long r, byte[] id) {
        if (!admit(h)) return;
        Map<Long, Map<Integer, String>> votes = type == T_PREVOTE ? msgs(h).prevotes : msgs(h).precommits;
        Map<Integer, String> byPeer = votes.computeIfAbsent(r, k -> new HashMap<>());
        String v = Hex.of(id);
        String prev = byPeer.putIfAbsent(from, v);
        if (prev != null && !prev.equals(v))
            ctx.log.accept("tendermint: el nodo " + from + " envió dos votos distintos en " + h + "/" + r);
        if (h == height && step == Step.WAIT) startRound(0);
    }

    // ------------------------------------------------------------------ algoritmo (§5.3)

    private void startRound(long r) {
        round = r;
        step = Step.PROPOSE;
        if (proposer(height, r) == self) {
            byte[] block = valid != null ? valid : buildBlock();
            broadcastProposal(r, validRound, block);
        } else {
            long h = height;
            loop.schedule(() -> {
                if (h == height && r == round && step == Step.PROPOSE) {
                    broadcastVote(T_PREVOTE, r, null);
                    step = Step.PREVOTE;
                    evaluate();
                    publish();
                }
            }, tPropose + r * tProposeDelta);
        }
    }

    /** Arma un bloque con la mempool en orden de llegada (§5.1). */
    private byte[] buildBlock() {
        List<byte[]> take = new ArrayList<>();
        long bytes = 0;
        long total = 8 + 4;
        for (byte[] e : mempool.values()) {
            if (!take.isEmpty() && (bytes + e.length > blockMaxBytes || total + 4 + e.length > MAX_BLOCK)) break;
            if (total + 4 + e.length > MAX_BLOCK) break;
            take.add(e);
            bytes += e.length;
            total += 4 + e.length;
        }
        WireWriter w = new WireWriter().u64(height).u32(take.size());
        for (byte[] e : take) w.bytes(e);
        return w.toBytes();
    }

    /** Evalúa las reglas hasta que ninguna cambie nada. */
    private void evaluate() {
        if (!active || step == Step.WAIT) {
            checkCatchup();
            return;
        }
        for (int guard = 0; guard < 64; guard++) {
            if (!evaluateOnce()) break;
        }
        checkCatchup();
    }

    private boolean evaluateOnce() {
        Msgs m = msgs(height);
        long h = height, r = round;
        Proposal p = m.proposals.get(r);

        // 22
        if (step == Step.PROPOSE && p != null && p.validRound == NONE) {
            boolean ok = isValid(p.block) && (lockedRound == NONE || Arrays.equals(locked, p.block));
            broadcastVote(T_PREVOTE, r, ok ? p.id : null);
            step = Step.PREVOTE;
            return true;
        }
        // 28
        if (step == Step.PROPOSE && p != null && p.validRound >= 0 && p.validRound < r
                && count(m.prevotes.get(p.validRound), p.id) >= q) {
            boolean ok = isValid(p.block) && (lockedRound <= p.validRound || Arrays.equals(locked, p.block));
            broadcastVote(T_PREVOTE, r, ok ? p.id : null);
            step = Step.PREVOTE;
            return true;
        }
        // 34
        if (step == Step.PREVOTE && size(m.prevotes.get(r)) >= q && fired34.add(r)) {
            loop.schedule(() -> {
                if (h == height && r == round && step == Step.PREVOTE) {
                    broadcastVote(T_PRECOMMIT, r, null);
                    step = Step.PRECOMMIT;
                    evaluate();
                    publish();
                }
            }, tPrevote + r * tPrevoteDelta);
            return true;
        }
        // 36
        if (p != null && (step == Step.PREVOTE || step == Step.PRECOMMIT) && count(m.prevotes.get(r), p.id) >= q
                && isValid(p.block) && !fired36.contains(r)) {
            fired36.add(r);
            if (step == Step.PREVOTE) {
                locked = p.block;
                lockedRound = r;
                out.track(ctx.wal.append(BLOQUEO, new WireWriter().u64(h).u32(r).bytes(p.block).toBytes(), true));
                broadcastVote(T_PRECOMMIT, r, p.id);
                step = Step.PRECOMMIT;
            }
            valid = p.block;
            validRound = r;
            return true;
        }
        // 44
        if (step == Step.PREVOTE && count(m.prevotes.get(r), "") >= q) {
            broadcastVote(T_PRECOMMIT, r, null);
            step = Step.PRECOMMIT;
            return true;
        }
        // 47
        if (size(m.precommits.get(r)) >= q && fired47.add(r)) {
            loop.schedule(() -> {
                if (h == height && r == round) {
                    startRound(r + 1);
                    evaluate();
                    publish();
                }
            }, tPrecommit + r * tPrecommitDelta);
            return true;
        }
        // 49: cualquier ronda
        if (!decidedHeight) {
            for (Map.Entry<Long, Map<Integer, String>> e : m.precommits.entrySet()) {
                String winner = majority(e.getValue());
                if (winner == null || winner.isEmpty()) continue;
                Proposal pr = m.proposals.get(e.getKey());
                if (pr != null && pr.id.equals(winner)) {
                    if (isValid(pr.block)) {
                        decide(pr.block, e.getKey());
                        return true;
                    }
                } else {
                    requestBlocks();                            // q PRECOMMIT de un bloque que no tiene (§5.3)
                }
            }
        }
        // 55
        long jump = -1;
        Set<Long> rounds = new HashSet<>();
        rounds.addAll(m.proposals.keySet());
        rounds.addAll(m.prevotes.keySet());
        rounds.addAll(m.precommits.keySet());
        for (long rr : rounds) {
            if (rr <= r) continue;
            Set<Integer> senders = new HashSet<>();
            Proposal pp = m.proposals.get(rr);
            if (pp != null) senders.add(proposer(h, rr));
            if (m.prevotes.get(rr) != null) senders.addAll(m.prevotes.get(rr).keySet());
            if (m.precommits.get(rr) != null) senders.addAll(m.precommits.get(rr).keySet());
            if (senders.size() >= d) jump = Math.max(jump, rr);
        }
        if (jump > r) {
            startRound(jump);
            return true;
        }
        return false;
    }

    /** id con al menos q votos, o null. */
    private String majority(Map<Integer, String> votes) {
        if (votes == null) return null;
        Map<String, Integer> c = new HashMap<>();
        for (String v : votes.values()) {
            int k = c.merge(v, 1, Integer::sum);
            if (k >= q) return v;
        }
        return null;
    }

    private static int count(Map<Integer, String> votes, String id) {
        if (votes == null) return 0;
        int k = 0;
        for (String v : votes.values()) if (v.equals(id)) k++;
        return k;
    }

    private static int size(Map<Integer, String> votes) {
        return votes == null ? 0 : votes.size();
    }

    /** valid(v) de §2. */
    private boolean isValid(byte[] block) {
        try {
            In in = new In(block);
            if (in.u64() != height) return false;
            long n = in.u32();
            for (long k = 0; k < n; k++) {
                byte[] e = in.bytes();
                if (e.length < 1 || e.length > MAX_ENTRY) return false;
            }
            in.end();
            return block.length <= MAX_BLOCK;
        } catch (In.Malformed m) {
            return false;
        }
    }

    private static List<byte[]> blockEntries(byte[] block) throws In.Malformed {
        In in = new In(block);
        in.u64();
        long n = in.u32();
        List<byte[]> l = new ArrayList<>();
        for (long k = 0; k < n; k++) l.add(in.bytes());
        return l;
    }

    // ------------------------------------------------------------------ difundir (§5.4)

    private static byte[] proposalPayload(long h, long r, long vr, byte[] block) {
        return new WireWriter().u64(h).u32(r).u32(vr < 0 ? UNKNOWN_ROUND : vr).bytes(block).toBytes();
    }

    private static byte[] votePayload(long h, long r, byte[] id) {
        return new WireWriter().u64(h).u32(r).bytes(id).toBytes();
    }

    private void broadcastProposal(long r, long vr, byte[] block) {
        String k = key(r, T_PROPOSAL);
        byte[] payload = sent.get(k);
        if (payload == null) {
            payload = proposalPayload(height, r, vr, block);
            out.track(ctx.wal.append(PROPUESTA, payload, true));
            sent.put(k, payload);
        }
        final byte[] fp = payload;
        out.emit(() -> ctx.peers.broadcast(ctx.ids, self, TendermintType.PROPOSAL, fp));
        try {
            In in = new In(payload);
            long h = in.u64();
            long rr = in.u32();
            long v = in.u32();
            onProposal(self, h, rr, v == UNKNOWN_ROUND ? NONE : v, in.bytes());
        } catch (In.Malformed impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Difunde un voto; {@code idHex} null es nil. Si ya había uno registrado para (ronda, tipo), difunde ese. */
    private void broadcastVote(int type, long r, String idHex) {
        String k = key(r, type);
        byte[] payload = sent.get(k);
        if (payload == null) {
            byte[] id = idHex == null ? new byte[0] : Hex.parse(idHex);
            payload = votePayload(height, r, id);
            out.track(ctx.wal.append(VOTO, new WireWriter().u64(height).u32(r).u8(type).bytes(id).toBytes(), true));
            sent.put(k, payload);
        }
        final byte[] fp = payload;
        int frame = type == T_PREVOTE ? TendermintType.PREVOTE : TendermintType.PRECOMMIT;
        out.emit(() -> ctx.peers.broadcast(ctx.ids, self, frame, fp));
        try {
            In in = new In(payload);
            long h = in.u64();
            long rr = in.u32();
            onVote(self, type, h, rr, in.bytes());
        } catch (In.Malformed impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** §5.5: reenvía a un par todo lo de «enviados». */
    private void resendSent(int peer) {
        for (Map.Entry<String, byte[]> e : sent.entrySet()) {
            int type = Integer.parseInt(e.getKey().substring(e.getKey().indexOf(':') + 1));
            int frame = type == T_PROPOSAL ? TendermintType.PROPOSAL
                    : type == T_PREVOTE ? TendermintType.PREVOTE : TendermintType.PRECOMMIT;
            byte[] payload = e.getValue();
            out.emit(() -> ctx.peers.send(peer, frame, payload));
        }
    }

    // ------------------------------------------------------------------ decidir

    private void decide(byte[] block, long r) {
        decidedHeight = true;
        // DECIDIDO se escribe enseguida; aplicar no espera el fsync, pero un BLOCK_RESP con este bloque sí (§7).
        out.track(ctx.wal.append(DECIDIDO, new WireWriter().u64(height).u32(r < 0 ? UNKNOWN_ROUND : r).bytes(block)
                .toBytes(), true));
        decided.add(block);
        List<byte[]> es;
        try {
            es = blockEntries(block);
        } catch (In.Malformed m) {
            throw new IllegalStateException("bloque decidido inválido", m);
        }
        for (byte[] e : es) mempool.remove(Hex.of(Hashes.sha256(e)));
        entries.addAll(es);
        deliver();
        received.remove(height);
        catchup.headMap(height + 1).clear();
        height++;
        round = 0;
        step = Step.WAIT;
        locked = null;
        valid = null;
        lockedRound = NONE;
        validRound = NONE;
        sent.clear();
        fired34.clear();
        fired36.clear();
        fired47.clear();
        decidedHeight = false;
        received.keySet().removeIf(h -> h < height);
        // §5.2: sale de la espera si hay entradas o mensajes guardados de la altura nueva.
        Msgs next = received.get(height);
        if (!mempool.isEmpty() || (next != null && next.any())) startRound(0);
    }

    private void deliver() {
        while (applied < entries.size()) {
            applied++;
            byte[] e = entries.get((int) (applied - 1));
            listener.onCommit(applied, e);
            List<CompletableFuture<Long>> fs = proposals.remove(Hex.of(Hashes.sha256(e)));
            if (fs != null) for (CompletableFuture<Long> f : fs) f.complete(applied);
        }
    }

    // ------------------------------------------------------------------ puesta al día (§6)

    /** BLOCK_REQ(altura) a todos, no más de uno por altura cada {@code catchup.interval}. */
    private void requestBlocks() {
        if (!active) return;
        long now = System.currentTimeMillis();
        Long last = lastRequest.get(height);
        if (last != null && now - last < catchupInterval) {
            if (!requestScheduled) {
                requestScheduled = true;
                loop.schedule(() -> {
                    requestScheduled = false;
                    requestBlocks();
                }, catchupInterval - (now - last));
            }
            return;
        }
        lastRequest.put(height, now);
        byte[] p = new WireWriter().u64(height).toBytes();
        out.emit(() -> ctx.peers.broadcast(ctx.ids, self, TendermintType.BLOCK_REQ, p));
    }

    private void onBlockReq(int peer, long h, Reply reply) {
        if (h < height && h >= 1) {
            List<byte[]> blocks = new ArrayList<>();
            long bytes = 0;
            for (long k = h; k < height; k++) {
                byte[] b = decided.get((int) (k - 1));
                if (!blocks.isEmpty() && bytes + b.length > blockMaxBytes) break;
                blocks.add(b);
                bytes += b.length;
            }
            WireWriter w = new WireWriter().u64(h).u32(blocks.size());
            for (byte[] b : blocks) w.bytes(b);
            byte[] p = w.toBytes();
            out.emit(() -> reply.send(TendermintType.BLOCK_RESP, p));
        } else if (h == height) {
            byte[] p = new WireWriter().u64(h).u32(0).toBytes();
            out.emit(() -> reply.send(TendermintType.BLOCK_RESP, p));
            resendSent(peer);
        }
    }

    private void onBlockResp(int peer, long h, List<byte[]> blocks) {
        if (h < 1) return;
        for (int k = 0; k < blocks.size(); k++) {
            long hk = h + k;
            if (hk < height) continue;
            catchup.computeIfAbsent(hk, x -> new HashMap<>()).putIfAbsent(peer, blocks.get(k));
        }
    }

    /** Decide la altura actual con un bloque que d pares enviaron igual (§6), y sigue con la siguiente. */
    private void checkCatchup() {
        boolean any = false;
        while (true) {
            Map<Integer, byte[]> got = catchup.get(height);
            if (got == null) break;
            byte[] chosen = null;
            for (byte[] b : got.values()) {
                int same = 0;
                for (byte[] c : got.values()) if (Arrays.equals(b, c)) same++;
                if (same >= d && isValid(b)) {
                    chosen = b;
                    break;
                }
            }
            if (chosen == null) break;
            decide(chosen, NONE);
            any = true;
        }
        if (any) requestBlocks();                               // por si la respuesta venía llena
    }

    // ------------------------------------------------------------------ estado (§10)

    private void publish() {
        int prop = proposer(height, round);
        Role role = prop == self && step != Step.WAIT ? Role.LEADER : Role.FOLLOWER;
        snapshot = new EngineState(self, role, height, round, prop, applied, applied);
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
