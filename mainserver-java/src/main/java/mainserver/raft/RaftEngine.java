package mainserver.raft;

import mainserver.consensus.CommitListener;
import mainserver.consensus.ConsensusEngine;
import mainserver.consensus.DurableOutbox;
import mainserver.consensus.EngineContext;
import mainserver.consensus.EngineState;
import mainserver.consensus.EventLoop;
import mainserver.consensus.NotLeaderException;
import mainserver.consensus.Role;
import mainserver.node.In;
import mainserver.node.Wal;
import mainserver.wire.Frame;
import mainserver.wire.RaftType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Raft según docs/raft.md (Ongaro y Ousterhout, figura 2). Todo el estado lo toca un solo hilo ({@link EventLoop});
 * las tramas que dependen de un registro salen después de su {@code fsync} ({@link DurableOutbox}).
 */
public final class RaftEngine implements ConsensusEngine {
    // Registros del WAL (raft.md §4)
    static final int TERMINO_VOTO = 1, ENTRADAS = 2, CONFIRMADO = 3;

    private final EngineContext ctx;
    private final int self;
    private final int quorum;
    private final long heartbeatMs, electionMin, electionMax, responseTimeoutMs, batchMaxBytes;
    private final EventLoop loop;
    private final DurableOutbox out;

    // Estado persistente (raft.md §2)
    private long currentTerm;
    private int votedFor;
    private final List<Long> logTerms = new ArrayList<>();
    private final List<byte[]> logEntries = new ArrayList<>();

    // Estado volátil
    private long commitIndex, appliedIndex, durableIndex;
    private Role role = Role.FOLLOWER;
    private int leaderId;
    private boolean active;
    private boolean termVoteDirty;
    private CommitListener listener;
    private ScheduledFuture<?> electionTimer, tickTimer;
    private final Set<Integer> votes = new HashSet<>();

    // Solo el líder, por par
    private final Map<Integer, Long> nextIndex = new HashMap<>(), matchIndex = new HashMap<>();
    private final Map<Integer, Boolean> pending = new HashMap<>();
    private final Map<Integer, Long> lastSent = new HashMap<>();
    private final Map<Long, CompletableFuture<Long>> proposals = new HashMap<>();

    private volatile EngineState snapshot;

    public RaftEngine(EngineContext ctx) {
        this.ctx = ctx;
        this.self = ctx.selfId;
        this.quorum = ctx.n() / 2 + 1;
        this.heartbeatMs = ctx.getLong("raft.heartbeat", 100);
        this.electionMin = ctx.getLong("raft.election.min", 1000);
        this.electionMax = Math.max(electionMin, ctx.getLong("raft.election.max", 2000));
        this.responseTimeoutMs = ctx.getLong("raft.response.timeout", 1000);
        this.batchMaxBytes = ctx.getLong("raft.batch.maxBytes", 524288);
        this.loop = new EventLoop("raft", ctx.log);
        this.out = new DurableOutbox(loop);
        publish();
    }

    // ------------------------------------------------------------------ arranque (raft.md §7)

    @Override
    public void start(CommitListener listener) throws IOException {
        this.listener = listener;
        long hint = 0;
        for (Wal.Record r : ctx.wal.records()) {
            In in = new In(r.payload);
            switch (r.type) {
                case TERMINO_VOTO:
                    currentTerm = in.u64();
                    votedFor = in.u8();
                    break;
                case ENTRADAS: {
                    long start = in.u64();
                    long n = in.u32();
                    if (start < 1 || start > lastIndex() + 1)
                        throw new IOException("registro ENTRADAS desde " + start + " con el log en " + lastIndex());
                    truncateFrom(start);
                    for (long k = 0; k < n; k++) {
                        logTerms.add(in.u64());
                        logEntries.add(in.bytes());
                    }
                    break;
                }
                case CONFIRMADO:
                    hint = Math.max(hint, in.u64());
                    break;
                default:
                    throw new IOException("registro de tipo desconocido en el WAL de Raft: " + r.type);
            }
        }
        commitIndex = Math.min(hint, lastIndex());
        durableIndex = lastIndex();
        deliver();
        publish();
    }

    @Override
    public void activate() {
        loop.execute(() -> {
            active = true;
            resetElection();
            tickTimer = loop.schedule(this::tick, tickPeriod());
            publish();
        });
    }

    private long tickPeriod() {
        return Math.max(5, Math.min(heartbeatMs, responseTimeoutMs) / 5);
    }

    // ------------------------------------------------------------------ propuestas (raft.md §5.4, §6)

    @Override
    public CompletableFuture<Long> propose(byte[] entry) {
        CompletableFuture<Long> f = new CompletableFuture<>();
        loop.execute(() -> {
            if (role != Role.LEADER) {
                f.completeExceptionally(new NotLeaderException(leaderId));
                return;
            }
            long index = appendLocal(entry);
            proposals.put(index, f);
            for (int p : ctx.ids) if (p != self) sendAppend(p);
            publish();
        });
        return f;
    }

    /** El líder agrega una entrada con su término: registro ENTRADAS; se cuenta a sí mismo tras el fsync. */
    private long appendLocal(byte[] entry) {
        long index = lastIndex() + 1;
        logTerms.add(currentTerm);
        logEntries.add(entry);
        byte[] rec = new WireWriter().u64(index).u32(1).u64(currentTerm).bytes(entry).toBytes();
        CompletableFuture<Void> d = ctx.wal.append(ENTRADAS, rec, true);
        // El líder puede enviar las entradas antes del fsync (raft.md §4); solo se cuenta a sí mismo después.
        d.thenRun(() -> loop.execute(() -> {
            if (index > durableIndex && index <= lastIndex()) durableIndex = index;
            if (role == Role.LEADER) advanceCommit();
            publish();
        }));
        return index;
    }

    // ------------------------------------------------------------------ tramas

    @Override
    public void onPeerFrame(int peer, Frame f, Reply reply) {
        loop.execute(() -> {
            if (!active) return;
            try {
                switch (f.type) {
                    case RaftType.REQUEST_VOTE: onRequestVote(new In(f.payload), reply); break;
                    case RaftType.REQUEST_VOTE_RESP: onVoteResp(peer, new In(f.payload)); break;
                    case RaftType.APPEND_ENTRIES: onAppendEntries(new In(f.payload), reply); break;
                    case RaftType.APPEND_ENTRIES_RESP: onAppendResp(peer, new In(f.payload)); break;
                    default: break;                                 // tipo desconocido: se ignora
                }
            } catch (In.Malformed m) {
                ctx.log.accept("raft: trama mal formada del nodo " + peer + ": " + m.getMessage());
            }
            afterHandler();
        });
    }

    @Override
    public void onPeerConnected(int peer, boolean outgoing) {
        if (!outgoing) return;
        loop.execute(() -> {
            if (role == Role.LEADER) {
                pending.put(peer, false);
                sendAppend(peer);
            }
        });
    }

    @Override
    public void onPeerDisconnected(int peer, boolean outgoing) {
        if (!outgoing) return;
        loop.execute(() -> pending.put(peer, false));
    }

    /** §5.1: un término mayor convierte en seguidor. */
    private void observeTerm(long t) {
        if (t > currentTerm) {
            currentTerm = t;
            votedFor = 0;
            role = Role.FOLLOWER;
            leaderId = 0;
            termVoteDirty = true;
        }
    }

    /**
     * INTERPRETACIÓN #19: si en una misma trama cambian término y voto (§5.1 y §5.5), se escribe un solo
     * TERMINO_VOTO con el valor final.
     */
    private void flushTermVote() {
        if (!termVoteDirty) return;
        termVoteDirty = false;
        out.track(ctx.wal.append(TERMINO_VOTO, new WireWriter().u64(currentTerm).u8(votedFor).toBytes(), true));
    }

    private void afterHandler() {
        flushTermVote();
        if (role != Role.LEADER && !proposals.isEmpty()) {
            // §6: un líder que deja de serlo responde REDIRECT o ERROR 5 a lo pendiente.
            NotLeaderException e = new NotLeaderException(leaderId);
            for (CompletableFuture<Long> f : proposals.values()) f.completeExceptionally(e);
            proposals.clear();
        }
        publish();
    }

    // §5.5
    private void onRequestVote(In in, Reply reply) throws In.Malformed {
        long t = in.u64();
        int c = in.u8();
        long lastIdxC = in.u64();
        long lastTermC = in.u64();
        observeTerm(t);
        long myLastTerm = termAt(lastIndex());
        boolean upToDate = lastTermC > myLastTerm || (lastTermC == myLastTerm && lastIdxC >= lastIndex());
        boolean granted = t == currentTerm && (votedFor == 0 || votedFor == c) && upToDate;
        if (granted) {
            if (votedFor != c) {
                votedFor = c;
                termVoteDirty = true;
            }
            resetElection();
        }
        flushTermVote();
        long term = currentTerm;
        byte[] resp = new WireWriter().u64(term).u8(granted ? 1 : 0).toBytes();
        out.emit(() -> reply.send(RaftType.REQUEST_VOTE_RESP, resp));
    }

    // §5.3
    private void onVoteResp(int peer, In in) throws In.Malformed {
        long t = in.u64();
        boolean granted = in.u8() == 1;
        observeTerm(t);
        if (role == Role.CANDIDATE && t == currentTerm && granted) {
            votes.add(peer);
            if (votes.size() >= quorum) becomeLeader();
        }
    }

    // §5.6
    private void onAppendEntries(In in, Reply reply) throws In.Malformed {
        long t = in.u64();
        int l = in.u8();
        long prevI = in.u64();
        long prevT = in.u64();
        long commitL = in.u64();
        long n = in.u32();
        List<Long> terms = new ArrayList<>();
        List<byte[]> entries = new ArrayList<>();
        for (long k = 0; k < n; k++) {
            terms.add(in.u64());
            entries.add(in.bytes());
        }
        if (t < currentTerm) {
            replyAppend(reply, false, 0);
            return;
        }
        observeTerm(t);
        role = Role.FOLLOWER;
        leaderId = l;
        resetElection();
        if (prevI > lastIndex() || termAt(prevI) != prevT) {
            replyAppend(reply, false, 0);
            return;
        }
        int k = -1;
        for (int j = 0; j < entries.size(); j++) {
            long idx = prevI + j + 1;
            if (idx > lastIndex() || termAt(idx) != terms.get(j)) {
                k = j;
                break;
            }
        }
        flushTermVote();
        if (k >= 0) {
            long from = prevI + k + 1;
            truncateFrom(from);
            WireWriter w = new WireWriter().u64(from).u32(entries.size() - k);
            for (int j = k; j < entries.size(); j++) {
                logTerms.add(terms.get(j));
                logEntries.add(entries.get(j));
                w.u64(terms.get(j)).bytes(entries.get(j));
            }
            out.track(ctx.wal.append(ENTRADAS, w.toBytes(), true));
            durableIndex = Math.min(durableIndex, from - 1);
        }
        long match = prevI + entries.size();
        if (commitL > commitIndex) {
            long c = Math.max(commitIndex, Math.min(commitL, match));
            if (c > commitIndex) {
                commitIndex = c;
                ctx.wal.append(CONFIRMADO, new WireWriter().u64(commitIndex).toBytes(), false);
                deliver();
            }
        }
        replyAppend(reply, true, match);
    }

    private void replyAppend(Reply reply, boolean ok, long match) {
        flushTermVote();
        byte[] resp = new WireWriter().u64(currentTerm).u8(ok ? 1 : 0).u64(ok ? match : 0).u64(lastIndex()).toBytes();
        out.emit(() -> reply.send(RaftType.APPEND_ENTRIES_RESP, resp));
    }

    // §5.4
    private void onAppendResp(int peer, In in) throws In.Malformed {
        long t = in.u64();
        boolean ok = in.u8() == 1;
        long match = in.u64();
        long lastF = in.u64();
        observeTerm(t);
        if (role != Role.LEADER || t < currentTerm) return;
        pending.put(peer, false);
        if (ok) {
            long m = Math.max(matchIndex.getOrDefault(peer, 0L), Math.min(match, lastIndex()));
            matchIndex.put(peer, m);
            nextIndex.put(peer, m + 1);
            advanceCommit();
        } else {
            long next = nextIndex.getOrDefault(peer, lastIndex() + 1);
            nextIndex.put(peer, Math.max(1, Math.min(next - 1, lastF + 1)));
        }
        if (nextIndex.get(peer) <= lastIndex()) sendAppend(peer);
    }

    // ------------------------------------------------------------------ roles

    private void resetElection() {
        EventLoop.cancel(electionTimer);
        if (!active) return;
        long d = electionMin + (electionMax > electionMin ? ThreadLocalRandom.current().nextLong(electionMax - electionMin + 1) : 0);
        electionTimer = loop.schedule(this::onElectionTimeout, d);
    }

    // §5.2 y §5.3
    private void onElectionTimeout() {
        if (role == Role.LEADER) return;
        role = Role.CANDIDATE;
        currentTerm++;
        votedFor = self;
        termVoteDirty = true;
        votes.clear();
        votes.add(self);
        leaderId = 0;
        resetElection();
        flushTermVote();
        byte[] rv = new WireWriter().u64(currentTerm).u8(self).u64(lastIndex()).u64(termAt(lastIndex())).toBytes();
        out.emit(() -> {
            for (int p : ctx.ids) if (p != self) ctx.peers.send(p, RaftType.REQUEST_VOTE, rv);
        });
        if (votes.size() >= quorum) becomeLeader();             // clúster de un nodo
        afterHandler();
    }

    private void becomeLeader() {
        role = Role.LEADER;
        leaderId = self;
        EventLoop.cancel(electionTimer);
        long next = lastIndex() + 1;
        for (int p : ctx.ids) {
            if (p == self) continue;
            nextIndex.put(p, next);
            matchIndex.put(p, 0L);
            pending.put(p, false);
            lastSent.put(p, 0L);
        }
        appendLocal(new byte[0]);                               // entrada vacía: confirma el término (§5.4)
        for (int p : ctx.ids) if (p != self) sendAppend(p);
        ctx.log.accept("raft: líder del término " + currentTerm);
    }

    /** Una petición pendiente por seguidor (§5.4). */
    private void sendAppend(int p) {
        if (role != Role.LEADER || Boolean.TRUE.equals(pending.get(p))) return;
        long now = System.currentTimeMillis();
        long next = nextIndex.getOrDefault(p, lastIndex() + 1);
        List<Integer> batch = new ArrayList<>();
        if (next <= lastIndex()) {
            long bytes = 0;
            for (long i = next; i <= lastIndex(); i++) {
                long size = 12 + entryAt(i).length;
                if (!batch.isEmpty() && bytes + size > batchMaxBytes) break;
                batch.add((int) i);
                bytes += size;
            }
        } else if (now - lastSent.getOrDefault(p, 0L) < heartbeatMs) {
            return;
        }
        long prevI = next - 1;
        WireWriter w = new WireWriter().u64(currentTerm).u8(self).u64(prevI).u64(termAt(prevI)).u64(commitIndex)
                .u32(batch.size());
        for (int i : batch) w.u64(termAt(i)).bytes(entryAt(i));
        byte[] payload = w.toBytes();
        lastSent.put(p, now);
        pending.put(p, true);
        out.emit(() -> {
            if (!ctx.peers.send(p, RaftType.APPEND_ENTRIES, payload)) {
                // sin conexión: se reintenta en el próximo tick
                loop.execute(() -> pending.put(p, false));
            }
        });
    }

    /** Latidos y reenvíos por plazo de respuesta. */
    private void tick() {
        try {
            if (role == Role.LEADER) {
                long now = System.currentTimeMillis();
                for (int p : ctx.ids) {
                    if (p == self) continue;
                    if (Boolean.TRUE.equals(pending.get(p)) && now - lastSent.getOrDefault(p, 0L) >= responseTimeoutMs)
                        pending.put(p, false);
                    sendAppend(p);
                }
            }
        } finally {
            tickTimer = loop.schedule(this::tick, tickPeriod());
        }
        publish();
    }

    /** Avanzar el confirmado (§5.4): solo por conteo de entradas del término actual. */
    private void advanceCommit() {
        for (long nIdx = lastIndex(); nIdx > commitIndex; nIdx--) {
            if (termAt(nIdx) != currentTerm) break;
            int count = durableIndex >= nIdx ? 1 : 0;
            for (long m : matchIndex.values()) if (m >= nIdx) count++;
            if (count >= quorum) {
                commitIndex = nIdx;
                ctx.wal.append(CONFIRMADO, new WireWriter().u64(commitIndex).toBytes(), false);
                deliver();
                break;
            }
        }
    }

    /** Entrega a la máquina de estados lo confirmado y no aplicado (§5.1). */
    private void deliver() {
        while (appliedIndex < commitIndex) {
            appliedIndex++;
            listener.onCommit(appliedIndex, entryAt(appliedIndex));
            CompletableFuture<Long> f = proposals.remove(appliedIndex);
            if (f != null) f.complete(appliedIndex);
        }
    }

    // ------------------------------------------------------------------ log

    private long lastIndex() {
        return logEntries.size();
    }

    private long termAt(long i) {
        return i == 0 || i > logTerms.size() ? 0 : logTerms.get((int) (i - 1));
    }

    private byte[] entryAt(long i) {
        return logEntries.get((int) (i - 1));
    }

    private void truncateFrom(long from) {
        while (logEntries.size() >= from) {
            logEntries.remove(logEntries.size() - 1);
            logTerms.remove(logTerms.size() - 1);
        }
        Iterator<Map.Entry<Long, CompletableFuture<Long>>> it = proposals.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, CompletableFuture<Long>> e = it.next();
            if (e.getKey() >= from) {
                e.getValue().completeExceptionally(new NotLeaderException(leaderId));
                it.remove();
            }
        }
    }

    // ------------------------------------------------------------------ estado

    private void publish() {
        snapshot = new EngineState(self, role, currentTerm, 0, leaderId, commitIndex, lastIndex());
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
