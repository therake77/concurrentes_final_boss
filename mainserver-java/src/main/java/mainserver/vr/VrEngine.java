package mainserver.vr;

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
import mainserver.wire.VrType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;

/**
 * Viewstamped Replication según docs/vr.md (Liskov y Cowling, 2012). Todo el estado lo toca un solo hilo
 * ({@link EventLoop}); las tramas que dependen de un registro salen después de su {@code fsync}.
 */
public final class VrEngine implements ConsensusEngine {
    // Registros del WAL (vr.md §4)
    static final int VISTA = 1, ENTRADAS = 2, CONFIRMADO = 3;
    static final long WINDOW = 1_000_004;

    private final EngineContext ctx;
    private final int self;
    private final int q;
    private final long heartbeatMs, viewChangeMs, batchMaxBytes;
    private final EventLoop loop;
    private final DurableOutbox out;

    // Persistente (vr.md §2)
    private long view, lastNormal;
    private final List<byte[]> log = new ArrayList<>();

    // Volátil
    private long commit, applied, durable;
    private long logEpoch;
    private boolean active;
    private CommitListener listener;
    private final Map<Integer, Long> ack = new HashMap<>();
    private final Map<Integer, Long> lastSent = new HashMap<>();
    private final Set<Integer> svc = new HashSet<>();
    private final Map<Integer, long[]> dvc = new HashMap<>();
    private boolean sentDvc, chosen;
    private boolean requesting;
    private ScheduledFuture<?> requestTimer, viewTimer, tickTimer;
    // Primario nuevo trayendo el log elegido (§5.5)
    private boolean fetching;
    private int fetchFrom;
    private long fetchOp, fetchCommit;
    // Primario: lo agregado y todavía no enviado en un PREPARE, y la cola por ventana llena
    private long unsentFrom;
    private boolean flushScheduled;
    private final ArrayDeque<Object[]> waiting = new ArrayDeque<>();
    private final Map<Long, CompletableFuture<Long>> proposals = new HashMap<>();

    private volatile EngineState snapshot;

    public VrEngine(EngineContext ctx) {
        this.ctx = ctx;
        this.self = ctx.selfId;
        this.q = ctx.n() / 2 + 1;
        this.heartbeatMs = ctx.getLong("vr.heartbeat", 100);
        this.viewChangeMs = ctx.getLong("vr.viewchange.timeout", 1500);
        this.batchMaxBytes = ctx.getLong("vr.batch.maxBytes", 524288);
        this.loop = new EventLoop("vr", ctx.log);
        this.out = new DurableOutbox(loop);
        publish();
    }

    // ------------------------------------------------------------------ ayudas

    private int primary(long v) {
        return ctx.ids[(int) Long.remainderUnsigned(v, ctx.n())];
    }

    private boolean normal() {
        return view == lastNormal;
    }

    private boolean isPrimary() {
        return normal() && primary(view) == self;
    }

    private long op() {
        return log.size();
    }

    // ------------------------------------------------------------------ arranque (vr.md §7)

    @Override
    public void start(CommitListener listener) throws IOException {
        this.listener = listener;
        long hint = 0;
        for (Wal.Record r : ctx.wal.records()) {
            In in = new In(r.payload);
            switch (r.type) {
                case VISTA:
                    view = in.u64();
                    lastNormal = in.u64();
                    break;
                case ENTRADAS: {
                    long from = in.u64();
                    long n = in.u32();
                    if (from < 1 || from > op() + 1)
                        throw new IOException("registro ENTRADAS desde " + from + " con op " + op());
                    while (log.size() >= from) log.remove(log.size() - 1);
                    for (long k = 0; k < n; k++) log.add(in.bytes());
                    break;
                }
                case CONFIRMADO:
                    hint = Math.max(hint, in.u64());
                    break;
                default:
                    throw new IOException("registro de tipo desconocido en el WAL de VR: " + r.type);
            }
        }
        commit = Math.min(hint, op());
        durable = op();
        unsentFrom = op() + 1;
        deliver();
        publish();
    }

    @Override
    public void activate() {
        loop.execute(() -> {
            active = true;
            if (!normal()) {
                startViewChange(view);                      // retoma el cambio a la vista actual
            } else if (primary(view) == self && !ctx.wal.created()) {
                // Un primario que vuelve no retoma (§7). INTERPRETACIÓN #11: «vuelve» quiere decir que reabrió un WAL
                // existente; con un WAL recién creado es el clúster nuevo de §7, sin cambio de vista.
                startViewChange(view + 1);
            } else {
                resetViewTimer();
            }
            tickTimer = loop.schedule(this::tick, Math.max(5, heartbeatMs / 2));
            publish();
        });
    }

    // ------------------------------------------------------------------ WAL

    /** Registro ENTRADAS: trunca desde {@code from} y agrega. {@code track}: lo que se envíe después espera el fsync. */
    private void writeEntries(long from, List<byte[]> entries, boolean track) {
        if (from <= op()) truncate(from);
        WireWriter w = new WireWriter().u64(from).u32(entries.size());
        for (byte[] e : entries) {
            log.add(e);
            w.bytes(e);
        }
        long end = op();
        long epoch = logEpoch;
        CompletableFuture<Void> d = ctx.wal.append(ENTRADAS, w.toBytes(), true);
        if (track) out.track(d);
        d.thenRun(() -> loop.execute(() -> {
            if (epoch == logEpoch && end > durable && end <= op()) durable = end;
            if (isPrimary()) advanceCommit();
            publish();
        }));
    }

    private void truncate(long from) {
        while (log.size() >= from) log.remove(log.size() - 1);
        logEpoch++;
        durable = Math.min(durable, from - 1);
        unsentFrom = Math.min(unsentFrom, from);
        Iterator<Map.Entry<Long, CompletableFuture<Long>>> it = proposals.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, CompletableFuture<Long>> e = it.next();
            if (e.getKey() >= from) {
                e.getValue().completeExceptionally(new NotLeaderException(0));
                it.remove();
            }
        }
    }

    private void writeView() {
        out.track(ctx.wal.append(VISTA, new WireWriter().u64(view).u64(lastNormal).toBytes(), true));
    }

    private void setCommit(long c) {
        long nc = Math.max(commit, Math.min(c, op()));
        if (nc > commit) {
            commit = nc;
            ctx.wal.append(CONFIRMADO, new WireWriter().u64(commit).toBytes(), false);
            deliver();
        }
    }

    private void deliver() {
        while (applied < commit) {
            applied++;
            listener.onCommit(applied, log.get((int) (applied - 1)));
            CompletableFuture<Long> f = proposals.remove(applied);
            if (f != null) f.complete(applied);
        }
    }

    // ------------------------------------------------------------------ envío

    /**
     * Toda trama sale después de publicar el estado: quien la reciba y consulte STATE_REQ ya ve lo que la motivó (p. ej.
     * el log truncado y la vista nueva tras un GET_STATE, escenario #12 de §10).
     */
    private void sendTo(int p, int type, byte[] payload) {
        out.emit(() -> {
            publish();
            ctx.peers.send(p, type, payload);
        });
    }

    private void sendAll(int type, byte[] payload) {
        long now = System.currentTimeMillis();
        for (int p : ctx.ids) {
            if (p == self) continue;
            lastSent.put(p, now);
            sendTo(p, type, payload);
        }
    }

    private void requestState(long v, long from) {
        requesting = true;
        sendTo(primary(v), VrType.GET_STATE, new WireWriter().u64(v).u64(from).toBytes());
        EventLoop.cancel(requestTimer);
        requestTimer = loop.schedule(() -> requesting = false, viewChangeMs);
    }

    // ------------------------------------------------------------------ propuestas (§5.2, §6)

    @Override
    public CompletableFuture<Long> propose(byte[] entry) {
        CompletableFuture<Long> f = new CompletableFuture<>();
        loop.execute(() -> {
            if (!isPrimary()) {
                f.completeExceptionally(new NotLeaderException(normal() ? primary(view) : 0));
                return;
            }
            waiting.add(new Object[] {entry, f});
            drainWaiting();
            publish();
        });
        return f;
    }

    /**
     * Entrada propia del nodo (no de un cliente) que este respaldo no puede ordenar: se la pasa al primario de la
     * vista con {@code REENVIO}. Quien la propuso ve el resultado al aplicarse; si se pierde (cambio de vista),
     * reintenta con la misma clave de idempotencia.
     */
    @Override
    public boolean reenviar(byte[] entry) {
        byte[] carga = new WireWriter().bytes(entry).toBytes();
        // El estado de la vista solo se lee desde el hilo del motor.
        loop.execute(() -> {
            if (normal() && primary(view) != self) sendTo(primary(view), VrType.REENVIO, carga);
        });
        return true;
    }

    /** {@code REENVIO} de un respaldo: el primario lo ordena como cualquier propuesta, sin nadie que espere. */
    private void onReenvio(In in) throws In.Malformed {
        byte[] entry = in.bytes();
        in.end();
        if (!isPrimary() || entry.length == 0) return;
        waiting.add(new Object[] {entry, new CompletableFuture<Long>()});
        drainWaiting();
    }

    /** Agrega las propuestas en espera mientras la ventana lo permita (§1). */
    private void drainWaiting() {
        long pendingBytes = 0;
        for (long i = commit + 1; i <= op(); i++) pendingBytes += 4 + log.get((int) (i - 1)).length;
        List<byte[]> add = new ArrayList<>();
        while (!waiting.isEmpty()) {
            byte[] e = (byte[]) waiting.peek()[0];
            if (pendingBytes + 4 + e.length > WINDOW) break;
            @SuppressWarnings("unchecked")
            CompletableFuture<Long> f = (CompletableFuture<Long>) waiting.poll()[1];
            pendingBytes += 4 + e.length;
            add.add(e);
            proposals.put(op() + add.size(), f);
        }
        if (add.isEmpty()) return;
        // El primario puede enviar el PREPARE antes del fsync; se cuenta a sí mismo después (§4).
        writeEntries(op() + 1, add, false);
        if (!flushScheduled) {
            flushScheduled = true;
            loop.execute(this::flushPrepares);
        }
    }

    /** Envía en PREPARE lo agregado y no enviado (lo que llegó mientras tanto va junto). */
    private void flushPrepares() {
        flushScheduled = false;
        if (!isPrimary()) return;
        while (unsentFrom <= op()) {
            long start = unsentFrom;
            long bytes = 0;
            List<byte[]> batch = new ArrayList<>();
            for (long i = start; i <= op(); i++) {
                byte[] e = log.get((int) (i - 1));
                if (!batch.isEmpty() && bytes + 4 + e.length > batchMaxBytes) break;
                batch.add(e);
                bytes += 4 + e.length;
            }
            WireWriter w = new WireWriter().u64(view).u64(start).u64(commit).u32(batch.size());
            for (byte[] e : batch) w.bytes(e);
            sendAll(VrType.PREPARE, w.toBytes());
            unsentFrom = start + batch.size();
        }
    }

    private void advanceCommit() {
        for (long n = op(); n > commit; n--) {
            int count = durable >= n ? 1 : 0;
            for (long a : ack.values()) if (a >= n) count++;
            if (count >= q) {
                setCommit(n);
                drainWaiting();
                break;
            }
        }
    }

    // ------------------------------------------------------------------ tramas

    @Override
    public void onPeerFrame(int peer, Frame f, Reply reply) {
        loop.execute(() -> {
            if (!active) return;
            try {
                In in = new In(f.payload);
                switch (f.type) {
                    case VrType.PREPARE: onPrepare(peer, in); break;
                    case VrType.PREPARE_OK: onPrepareOk(peer, in); break;
                    case VrType.COMMIT: onCommitFrame(peer, in); break;
                    case VrType.START_VIEW_CHANGE: onStartViewChange(peer, in); break;
                    case VrType.DO_VIEW_CHANGE: onDoViewChange(peer, in); break;
                    case VrType.START_VIEW: onStartView(peer, in); break;
                    case VrType.GET_STATE: onGetState(peer, in, reply); break;
                    case VrType.NEW_STATE: onNewState(peer, in); break;
                    case VrType.REENVIO: onReenvio(in); break;
                    default: break;
                }
            } catch (In.Malformed m) {
                ctx.log.accept("vr: trama mal formada del nodo " + peer + ": " + m.getMessage());
            }
            publish();
        });
    }

    /** §5.1: PREPARE o COMMIT de una vista mayor, o de la actual estando en cambio: transferencia de estado. */
    private boolean needsTransfer(long v) {
        if (v > view || (v == view && !normal())) {
            stateTransfer(v);
            return true;
        }
        return false;
    }

    private void onPrepare(int p, In in) throws In.Malformed {
        long v = in.u64();
        long start = in.u64();
        long c = in.u64();
        long n = in.u32();
        List<byte[]> entries = new ArrayList<>();
        for (long k = 0; k < n; k++) entries.add(in.bytes());
        if (v < view || needsTransfer(v)) return;
        if (primary(view) == self) return;
        resetViewTimer();
        if (start > op() + 1) {
            if (!requesting) requestState(view, op());
            return;
        }
        List<byte[]> fresh = new ArrayList<>();
        for (int k = 0; k < entries.size(); k++) if (start + k > op()) fresh.add(entries.get(k));
        if (!fresh.isEmpty()) writeEntries(op() + 1, fresh, true);
        setCommit(c);
        sendTo(primary(view), VrType.PREPARE_OK, new WireWriter().u64(view).u64(op()).toBytes());
    }

    private void onPrepareOk(int p, In in) throws In.Malformed {
        long v = in.u64();
        long o = in.u64();
        if (v != view || !isPrimary()) return;
        ack.put(p, Math.max(ack.getOrDefault(p, 0L), Math.min(o, op())));
        advanceCommit();
    }

    private void onCommitFrame(int p, In in) throws In.Malformed {
        long v = in.u64();
        long c = in.u64();
        long opP = in.u64();
        if (v < view || needsTransfer(v)) return;
        if (primary(view) == self) return;
        resetViewTimer();
        setCommit(c);
        if (op() < opP && !requesting) requestState(view, op());
    }

    private void onStartViewChange(int p, In in) throws In.Malformed {
        long w = in.u64();
        if (w < view) return;
        if (w > view) startViewChange(w);
        if (w != view || normal()) return;
        svc.add(p);
        if (svc.size() >= q - 1 && !sentDvc) {
            sentDvc = true;
            sendDoViewChange();
        }
    }

    private void sendDoViewChange() {
        int prim = primary(view);
        if (prim == self) {
            dvc.put(self, new long[] {lastNormal, op(), commit});
            checkDoViewChange();
        } else {
            sendTo(prim, VrType.DO_VIEW_CHANGE, new WireWriter().u64(view).u64(lastNormal).u64(op()).u64(commit).toBytes());
        }
    }

    private void onDoViewChange(int p, In in) throws In.Malformed {
        long w = in.u64();
        long vn = in.u64();
        long o = in.u64();
        long c = in.u64();
        if (w < view) return;
        if (w > view) startViewChange(w);
        if (w != view || normal() || primary(w) != self) return;
        dvc.put(p, new long[] {vn, o, c});
        checkDoViewChange();
    }

    /** §5.5: con q DO_VIEW_CHANGE elige el mejor log y lo trae si no es el propio. */
    private void checkDoViewChange() {
        if (chosen || dvc.size() < q) return;
        chosen = true;
        int best = -1;
        long bestVn = 0, bestOp = 0, cMax = 0;
        for (Map.Entry<Integer, long[]> e : dvc.entrySet()) {
            int id = e.getKey();
            long vn = e.getValue()[0], o = e.getValue()[1];
            cMax = Math.max(cMax, e.getValue()[2]);
            boolean better;
            if (best < 0) better = true;
            else if (vn != bestVn) better = vn > bestVn;
            else if (o != bestOp) better = o > bestOp;
            else better = best != self && (id == self || id < best);      // empate: yo, si no el menor id
            if (better) {
                best = id;
                bestVn = vn;
                bestOp = o;
            }
        }
        fetchOp = bestOp;
        fetchCommit = cMax;
        if (best == self) {
            finishStartView();
            return;
        }
        long from = lastNormal == bestVn ? op() : commit;
        // INTERPRETACIÓN #8: la truncación de §5.5 se escribe siempre que el log propio tenga algo después de
        // «desde», con ENTRADAS(desde + 1, []), aunque no haga falta pedir nada.
        if (op() > from) writeEntries(from + 1, new ArrayList<>(), true);
        if (from < fetchOp) {
            fetching = true;
            fetchFrom = best;
            sendTo(best, VrType.GET_STATE, new WireWriter().u64(view).u64(from).toBytes());
        } else {
            finishStartView();
        }
    }

    /** Arrancar la vista como primario nuevo (§5.5). */
    private void finishStartView() {
        fetching = false;
        if (op() > fetchOp) writeEntries(fetchOp + 1, new ArrayList<>(), true);
        lastNormal = view;
        setCommit(fetchCommit);
        writeView();
        ack.clear();
        for (int p : ctx.ids) if (p != self) ack.put(p, 0L);
        EventLoop.cancel(viewTimer);
        long d = commit;
        long bytes = 0;
        for (long i = commit + 1; i <= op(); i++) bytes += 4 + log.get((int) (i - 1)).length;
        while (bytes > WINDOW && d < op()) {
            d++;
            bytes -= 4 + log.get((int) (d - 1)).length;
        }
        WireWriter w = new WireWriter().u64(view).u64(op()).u64(commit).u64(d).u32(op() - d);
        for (long i = d + 1; i <= op(); i++) w.bytes(log.get((int) (i - 1)));
        sendAll(VrType.START_VIEW, w.toBytes());
        unsentFrom = op() + 1;
        ctx.log.accept("vr: primario de la vista " + view);
        advanceCommit();
    }

    private void onStartView(int p, In in) throws In.Malformed {
        long w = in.u64();
        long o = in.u64();
        long c = in.u64();
        long d = in.u64();
        long n = in.u32();
        List<byte[]> entries = new ArrayList<>();
        for (long k = 0; k < n; k++) entries.add(in.bytes());
        if (!(w > view || (w == view && !normal()))) return;
        failProposals();
        long base = commit;
        if (base >= d) {
            int skip = (int) (base - d);
            writeEntries(base + 1, skip < entries.size() ? new ArrayList<>(entries.subList(skip, entries.size()))
                    : new ArrayList<>(), true);
        } else {
            writeEntries(base + 1, new ArrayList<>(), true);
        }
        enterView(w);
        setCommit(c);
        resetViewTimer();
        if (op() < o) {
            requestState(w, op());
        } else {
            sendTo(primary(w), VrType.PREPARE_OK, new WireWriter().u64(w).u64(op()).toBytes());
        }
    }

    private void onGetState(int p, In in, Reply reply) throws In.Malformed {
        long v = in.u64();
        long from = in.u64();
        if (v != view) return;
        if (!(normal() || primary(view) == p)) return;
        List<byte[]> batch = new ArrayList<>();
        long bytes = 0;
        for (long i = from + 1; i <= op(); i++) {
            byte[] e = log.get((int) (i - 1));
            if (!batch.isEmpty() && bytes + 4 + e.length > batchMaxBytes) break;
            batch.add(e);
            bytes += 4 + e.length;
        }
        WireWriter w = new WireWriter().u64(view).u64(op()).u64(commit).u64(from).u32(batch.size());
        for (byte[] e : batch) w.bytes(e);
        byte[] payload = w.toBytes();
        out.emit(() -> {
            publish();
            reply.send(VrType.NEW_STATE, payload);
        });
    }

    private void onNewState(int p, In in) throws In.Malformed {
        long v = in.u64();
        long opR = in.u64();
        long c = in.u64();
        long from = in.u64();
        long n = in.u32();
        List<byte[]> entries = new ArrayList<>();
        for (long k = 0; k < n; k++) entries.add(in.bytes());
        if (v != view || from != op()) return;
        if (fetching && !normal() && primary(view) == self) {
            if (p != fetchFrom) return;
            long room = fetchOp - op();
            if (entries.size() > room) entries = new ArrayList<>(entries.subList(0, (int) Math.max(0, room)));
            if (!entries.isEmpty()) writeEntries(op() + 1, entries, true);
            if (op() < fetchOp && !entries.isEmpty()) {
                sendTo(fetchFrom, VrType.GET_STATE, new WireWriter().u64(view).u64(op()).toBytes());
            } else {
                finishStartView();
            }
            return;
        }
        if (!normal() || primary(view) == self) return;
        requesting = false;
        EventLoop.cancel(requestTimer);
        resetViewTimer();
        if (!entries.isEmpty()) writeEntries(op() + 1, entries, true);
        setCommit(c);
        if (op() < opR) {
            requestState(view, op());
        } else {
            sendTo(primary(view), VrType.PREPARE_OK, new WireWriter().u64(view).u64(op()).toBytes());
        }
    }

    // ------------------------------------------------------------------ cambio de vista

    /** §5.4 */
    private void startViewChange(long w) {
        view = w;
        svc.clear();
        dvc.clear();
        sentDvc = false;
        chosen = false;
        fetching = false;
        writeView();
        failProposals();
        sendAll(VrType.START_VIEW_CHANGE, new WireWriter().u64(w).toBytes());
        resetViewTimer();
        ctx.log.accept("vr: cambio a la vista " + w);
    }

    /** §5.6, transferencia de estado al ver una vista mayor. */
    private void stateTransfer(long w) {
        failProposals();
        writeEntries(commit + 1, new ArrayList<>(), true);
        enterView(w);
        resetViewTimer();
        requestState(w, op());
    }

    private void enterView(long w) {
        view = w;
        lastNormal = w;
        writeView();
        svc.clear();
        dvc.clear();
        sentDvc = false;
        chosen = false;
        fetching = false;
    }

    /** Al dejar de ser primario, lo pendiente recibe ERROR 5 (§5.4, §6). */
    private void failProposals() {
        NotLeaderException e = new NotLeaderException(0);
        for (CompletableFuture<Long> f : proposals.values()) f.completeExceptionally(e);
        proposals.clear();
        while (!waiting.isEmpty()) {
            @SuppressWarnings("unchecked")
            CompletableFuture<Long> f = (CompletableFuture<Long>) waiting.poll()[1];
            f.completeExceptionally(e);
        }
    }

    private void resetViewTimer() {
        EventLoop.cancel(viewTimer);
        if (!active) return;
        viewTimer = loop.schedule(this::onViewTimeout, viewChangeMs);
    }

    private void onViewTimeout() {
        // INTERPRETACIÓN #9: el primario en estado normal no tiene plazo de cambio de vista (§5.3 habla de la réplica).
        if (isPrimary()) return;
        startViewChange(view + 1);
        publish();
    }

    /** Latidos del primario (COMMIT) y reenvío de los mensajes del cambio de vista. */
    private void tick() {
        try {
            long now = System.currentTimeMillis();
            if (isPrimary()) {
                for (int p : ctx.ids) {
                    if (p == self) continue;
                    if (now - lastSent.getOrDefault(p, 0L) >= heartbeatMs) {
                        lastSent.put(p, now);
                        sendTo(p, VrType.COMMIT, new WireWriter().u64(view).u64(commit).u64(op()).toBytes());
                    }
                }
            } else if (!normal() && now - lastSent.getOrDefault(-1, 0L) >= heartbeatMs) {
                lastSent.put(-1, now);
                byte[] s = new WireWriter().u64(view).toBytes();
                for (int p : ctx.ids) if (p != self) sendTo(p, VrType.START_VIEW_CHANGE, s);
                if (sentDvc && primary(view) != self) sendDoViewChange();
            }
        } finally {
            tickTimer = loop.schedule(this::tick, Math.max(5, heartbeatMs / 2));
        }
    }

    // ------------------------------------------------------------------ estado

    private void publish() {
        boolean prim = isPrimary();
        snapshot = new EngineState(self, prim ? Role.LEADER : Role.FOLLOWER, view, 0, normal() ? primary(view) : 0,
                commit, op());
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
