package mainserver.node;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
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
 * <p>Una conexión recibe {@code EVENT} solo después de {@code SUBSCRIBE} (interfaces.md §2.3): primero los índices que
 * le faltan desde el que pidió y luego en vivo, sin huecos ni repeticiones.
 */
public final class Applier implements CommitListener {
    private final Node node;
    private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private final Thread thread;

    /** Conexión que recibe {@code EVENT} de los índices mayores que {@code desde}. */
    record Suscripcion(Conn conn, long desde) {}

    /**
     * Quien espera la aplicación de una clave: un cliente con su {@code SUBMIT} ({@code conn}) o el propio nodo
     * ({@code alAplicar}, con el resultado y el índice; ver {@link Proponedor}).
     */
    static final class Waiter {
        final Conn conn;
        final long reqId;
        final BiConsumer<Integer, Long> alAplicar;
        final AtomicBoolean done = new AtomicBoolean();

        Waiter(Conn conn, long reqId) {
            this(conn, reqId, null);
        }

        Waiter(Conn conn, long reqId, BiConsumer<Integer, Long> alAplicar) {
            this.conn = conn;
            this.reqId = reqId;
            this.alAplicar = alAplicar;
        }
    }

    /** Entrada ya aplicada, para los módulos que reaccionan al log (monitor, entrenamiento). */
    public record Aplicada(long indice, byte[] entrada, int resultado) {}

    /** Clave de espera: origen y seq del sobre. */
    record Clave(String origen, long seq) {}

    private final Set<Suscripcion> suscripciones = ConcurrentHashMap.newKeySet();
    private final Map<Clave, List<Waiter>> esperas = new ConcurrentHashMap<>();
    /** Aviso al almacén de los blobs que el log empieza a referenciar. */
    private volatile Consumer<List<String>> blobsHook;
    /** Avisos de cada entrada aplicada; se llaman desde el aplicador y deben volver enseguida (solo encolar). */
    private final List<Consumer<Aplicada>> oyentes = new CopyOnWriteArrayList<>();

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

    /** Agrega un oyente de las entradas aplicadas (también las que se reaplican del WAL al arrancar). */
    public void alAplicar(Consumer<Aplicada> oyente) {
        oyentes.add(oyente);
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
                    if (!w.done.compareAndSet(false, true)) continue;
                    if (w.alAplicar != null) {
                        w.alAplicar.accept(result, index);
                    } else {
                        respond(w.conn, w.reqId, result, index);
                    }
                }
            }
        }
        if (!a.nuevosBlobs().isEmpty()) {
            Consumer<List<String>> h = blobsHook;
            if (h != null) h.accept(a.nuevosBlobs());
        }
        if (!oyentes.isEmpty()) {
            Aplicada ap = new Aplicada(it.index(), it.entry(), a.result());
            for (Consumer<Aplicada> o : oyentes) {
                try {
                    o.accept(ap);
                } catch (RuntimeException e) {
                    Node.log("aplicador: error de un oyente: " + e);
                }
            }
        }
    }

    static void respond(Conn c, long reqId, int result, long index) {
        if (result == StateMachine.OK) {
            c.send(MessageType.SUBMIT_OK, new WireWriter().u64(reqId).u64(index).toBytes());
        } else {
            int code = result == StateMachine.INTERNAL ? 99 : result;
            c.send(MessageType.ERROR, Node.error(code, reqId, errorText(code)));
        }
    }

    static String errorText(int code) {
        switch (code) {
            case 1: return "petición mal formada";
            case 5: return "sin quórum";
            case 10: return "blob no encontrado";
            case 12: return "tipo de entrada no permitido a clientes";
            case 13: return "brecha demasiado grande; usar HISTORY_REQ";
            case 20: return "foto sin rostro";
            case 21: return "foto con más de un rostro";
            case 22: return "foto no encontrada o ilegible";
            case 23: return "subsistema de IA no disponible";
            case 30: return "tipo de entrada desconocido";
            case 31: return "campo inválido";
            case 32: return "ya existe";
            case 33: return "no existe";
            case 34: return "versión de modelo obsoleta";
            case 35: return "galería desactualizada";
            default: return "interno";
        }
    }

    // ------------------------------------------------------------------ registro desde los hilos de clientes

    static final long MAX_BRECHA = 10_000;

    /**
     * {@code SUBSCRIBE}: envía los {@code EVENT} de {@code desde + 1} hasta el último aplicado y deja la conexión
     * suscrita a los siguientes, todo con el monitor de la máquina de estados tomado (no se pierde ni se repite un
     * índice). Devuelve el último índice aplicado, o -1 si la brecha supera {@link #MAX_BRECHA}.
     */
    long suscribir(Conn conn, long desde) {
        synchronized (node.sm) {
            long ultimo = node.sm.lastIndex();
            if (Long.compareUnsigned(desde, ultimo) < 0 && ultimo - desde > MAX_BRECHA) return -1;
            desuscribir(conn);
            for (long i = desde + 1; Long.compareUnsigned(i, ultimo) <= 0 && i > 0; i++) {
                conn.send(MessageType.EVENT, new WireWriter().u64(i).bytes(node.sm.clientView(i)).toBytes());
            }
            suscripciones.add(new Suscripcion(conn, Long.compareUnsigned(desde, ultimo) > 0 ? desde : ultimo));
            return ultimo;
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

    /** Espera interna del nodo: {@code alAplicar(resultado, índice)} al aplicarse (origen, seq). */
    Waiter esperar(String origen, long seq, BiConsumer<Integer, Long> alAplicar) {
        Waiter w = new Waiter(null, 0, alAplicar);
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
