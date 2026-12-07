package mainserver.consensus;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;

/**
 * Regla de oro de wal.md §5: ninguna trama sale antes de que sea durable todo registro que se escribió antes que ella.
 * Como el WAL escribe en orden, basta con esperar al último registro durable pedido. Las tramas salen en el orden en
 * que se emitieron. Se usa solo desde el hilo del motor ({@link EventLoop}).
 */
public final class DurableOutbox {
    private final EventLoop loop;
    private final ArrayDeque<Object[]> pending = new ArrayDeque<>();
    private CompletableFuture<Void> lastSync = CompletableFuture.completedFuture(null);

    public DurableOutbox(EventLoop loop) {
        this.loop = loop;
    }

    /** Registra un registro durable recién encolado en el WAL: lo que se emita después espera a su {@code fsync}. */
    public void track(CompletableFuture<Void> durable) {
        lastSync = durable;
        durable.whenComplete((v, e) -> loop.execute(this::flush));
    }

    /** Envía ya si no hay nada pendiente de durabilidad; si no, cuando lo sea. */
    public void emit(Runnable send) {
        if (pending.isEmpty() && lastSync.isDone()) {
            send.run();
        } else {
            pending.add(new Object[] {lastSync, send});
        }
    }

    private void flush() {
        while (!pending.isEmpty()) {
            @SuppressWarnings("unchecked")
            CompletableFuture<Void> gate = (CompletableFuture<Void>) pending.peek()[0];
            if (!gate.isDone()) return;
            ((Runnable) pending.poll()[1]).run();
        }
    }
}
