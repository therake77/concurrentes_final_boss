package mainserver.node;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import mainserver.consensus.CommitListener;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;

/**
 * Hilo aplicador (adaptado de Dog): recibe lo confirmado del motor, lo aplica a la máquina de estados en orden y
 * desde un solo hilo, envía los {@code EVENT} a los clientes suscritos y responde a quienes esperan un
 * {@code SUBMIT}.
 *
 * <p><b>Hilos:</b> uno, {@code aplicador}. <b>Candados:</b> aplica y envía los {@code EVENT} con el monitor de la
 * máquina de estados tomado, igual que {@link #suscribir}, así un cliente que se suscribe no pierde ni repite
 * índices. {@code suscripciones} y {@code esperas} son colecciones concurrentes.
 *
 * <p>PROVISIONAL: el protocolo cliente↔{@code MainServer} no está en interfaces.md. Mientras tanto, toda conexión
 * del puerto de clientes queda suscrita a los {@code EVENT} desde que se conecta (en Dog hacía falta {@code LOGIN}).
 */
public final class Applier implements CommitListener {
    private final Node node;
    private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private final Thread thread;

    /** Conexión que recibe {@code EVENT} de los índices mayores que {@code desde}. */
    record Suscripcion(Conn conn, long desde) {}

    /** Un cliente que espera la respuesta a su {@code SUBMIT}. */
    static final class Waiter {
        final Conn conn;
        final long reqId;
        final AtomicBoolean done = new AtomicBoolean();

        Waiter(Conn conn, long reqId) {
            this.conn = conn;
            this.reqId = reqId;
        }
    }

    /** Clave de espera: origen y seq del sobre. */
    record Clave(String origen, long seq) {}

    private final Set<Suscripcion> suscripciones = ConcurrentHashMap.newKeySet();
    private final Map<Clave, List<Waiter>> esperas = new ConcurrentHashMap<>();
    /** Aviso al almacén de los blobs que el log empieza a referenciar. */
    private volatile Consumer<List<String>> blobsHook;

    private record Item(long index, byte[] entry) {}

    Applier(Node node) {
        this.node = node;
        this.thread = new Thread(this::run, "aplicador");
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    void setBlobsHook(Consumer<List<String>> hook) {
        this.blobsHook = hook;
    }

    @Override
    public void onCommit(long index, byte[] entry) {
        queue.add(new Item(index, entry));
    }

    /** Espera a que se aplique todo lo encolado hasta ahora. */
    void awaitApplied() throws InterruptedException {
        CountDownLatch l = new CountDownLatch(1);
        queue.add(l);
        l.await();
    }

    private void run() {
        try {
            while (true) {
                Object o = queue.take();
                if (o instanceof CountDownLatch l) {
                    l.countDown();
                    continue;
                }
                apply((Item) o);
            }
        } catch (InterruptedException e) {
            // cerrando
        } catch (RuntimeException e) {
            Main.abort("error al aplicar una entrada: " + e);
        }
    }

    private void apply(Item it) {
        StateMachine sm = node.sm;
        StateMachine.Applied a;
        synchronized (sm) {
            a = sm.apply(it.index(), it.entry());
            byte[] event = new WireWriter().u64(it.index()).bytes(sm.clientView(it.index())).toBytes();
            for (Suscripcion s : suscripciones) {
                if (s.conn().isClosed()) {
                    suscripciones.remove(s);
                } else if (it.index() > s.desde()) {
                    s.conn().send(MessageType.EVENT, event);
                }
            }
        }
        if (a.sobre() != null) {
            List<Waiter> ws = esperas.remove(new Clave(a.sobre().origen(), a.sobre().seq()));
            if (ws != null) {
                long index = a.result() == StateMachine.DUPLICATE ? a.originalIndex() : a.index();
                int result = a.result() == StateMachine.DUPLICATE ? a.originalResult() : a.result();
                for (Waiter w : ws) {
                    if (w.done.compareAndSet(false, true)) respond(w.conn, w.reqId, result, index);
                }
            }
        }
        if (!a.nuevosBlobs().isEmpty()) {
            Consumer<List<String>> h = blobsHook;
            if (h != null) h.accept(a.nuevosBlobs());
        }
    }

    static void respond(Conn c, long reqId, int result, long index) {
        if (result == StateMachine.OK) {
            c.send(MessageType.SUBMIT_OK, new WireWriter().u64(reqId).u64(index).toBytes());
        } else {
            c.send(MessageType.ERROR, Node.error(result, reqId, errorText(result)));
        }
    }

    static String errorText(int code) {
        switch (code) {
            case 1: return "petición mal formada";
            case 5: return "sin quórum";
            case 10: return "trozo no encontrado";
            default: return "interno";
        }
    }

    // ------------------------------------------------------------------ registro desde los hilos de clientes

    /** Suscribe la conexión a los {@code EVENT} posteriores al último índice aplicado. Devuelve ese índice. */
    long suscribir(Conn conn) {
        synchronized (node.sm) {
            long desde = node.sm.lastIndex();
            suscripciones.add(new Suscripcion(conn, desde));
            return desde;
        }
    }

    void desuscribir(Conn conn) {
        suscripciones.removeIf(s -> s.conn() == conn);
    }

    /** Registra a quien espera la aplicación de (origen, seq). Se llama <b>antes</b> de proponer. */
    Waiter await(String origen, long seq, Conn conn, long reqId) {
        Waiter w = new Waiter(conn, reqId);
        esperas.computeIfAbsent(new Clave(origen, seq), k -> new CopyOnWriteArrayList<>()).add(w);
        return w;
    }

    /** Quita a quien espera (el motor rechazó la propuesta). Devuelve {@code true} si todavía no se le respondió. */
    boolean cancel(String origen, long seq, Waiter w) {
        List<Waiter> ws = esperas.get(new Clave(origen, seq));
        if (ws != null) ws.remove(w);
        return w.done.compareAndSet(false, true);
    }
}
