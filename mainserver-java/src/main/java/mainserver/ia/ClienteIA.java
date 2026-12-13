package mainserver.ia;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import mainserver.node.Conn;
import mainserver.node.In;
import mainserver.wire.Frame;
import mainserver.wire.IaType;
import mainserver.wire.MessageType;

/**
 * Cliente de {@code MainServer} hacia los {@code AIController} (interfaces.md §3): una conexión a <b>cada</b>
 * controller, saludo con {@code AI_HELLO}, reparto de las peticiones y reintento en el otro ante plazo vencido,
 * {@code ERROR} o conexión caída.
 *
 * <ul>
 *   <li>{@code EMBED}: plazo de 1 s por intento (D-35). {@code VERSION_NOT_LOADED} se reintenta a los 500 ms;
 *       {@code BUSY} termina con {@link Ocupado} (el pipeline descarta el frame).
 *   <li>{@code GET_MODEL}: junta las partes, comprueba el SHA-256; plazo de 30 s por intento.
 *   <li>{@code TRAIN}: a un controller; si no responde {@code TRAIN_ACK}, al otro.
 *   <li>{@code TRAIN_STATUS} y {@code MODEL_READY} (sin {@code reqId}) van a los {@link Oyente}.
 * </ul>
 *
 * <p><b>Hilos:</b> uno por controller ({@code ia-<host:puerto>}, daemon): conecta, saluda, lee tramas y reconecta con
 * espera creciente; las escrituras salen por la cola de {@link Conn}. Uno de plazos ({@code ia-plazos}) para los
 * vencimientos y reintentos. <b>Candados:</b> ninguno; las peticiones en vuelo están en mapas concurrentes por
 * enlace y la conexión vigente de cada enlace es {@code volatile}.
 */
public final class ClienteIA implements AutoCloseable {
    /** No hay ningún controller que responda (para {@code ENROLL}: {@code ERROR 23}). */
    public static final class SinIA extends Exception {
        private static final long serialVersionUID = 1L;

        public SinIA(String motivo) {
            super(motivo);
        }
    }

    /** El controller respondió {@code BUSY}: cola llena. */
    public static final class Ocupado extends Exception {
        private static final long serialVersionUID = 1L;

        public Ocupado() {
            super("controller ocupado");
        }
    }

    /** {@code ERROR} del controller. */
    public static final class ErrorIA extends Exception {
        private static final long serialVersionUID = 1L;
        public final int codigo;

        ErrorIA(int codigo, String mensaje) {
            super("ERROR " + codigo + ": " + mensaje);
            this.codigo = codigo;
        }
    }

    /** Avisos sin {@code reqId} de los controllers. Se llaman desde el hilo del enlace: deben volver enseguida. */
    public interface Oyente {
        default void estadoEntrenamiento(MensajesIA.EstadoEntrenamiento e) {}

        default void modeloListo(MensajesIA.ModeloListo m) {}
    }

    /** Plazos en milisegundos. */
    public record Plazos(long embedMs, long reintentoSinModeloMs, long modeloMs, long trainMs, long conexionMs) {
        public static Plazos porDefecto() {
            return new Plazos(1000, 500, 30_000, 5000, 2000);
        }
    }

    private final int idInstancia;
    private final String corrida;
    private final Plazos plazos;
    private final List<Enlace> enlaces = new ArrayList<>();
    private final List<Oyente> oyentes = new CopyOnWriteArrayList<>();
    private final AtomicLong reqIds = new AtomicLong();
    private final AtomicInteger turno = new AtomicInteger();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ia-plazos");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean cerrado;

    /** @param direcciones {@code host:puerto} de cada controller (1 o 2) */
    public ClienteIA(List<String> direcciones, int idInstancia, String corrida, Plazos plazos) {
        this.idInstancia = idInstancia;
        this.corrida = corrida;
        this.plazos = plazos;
        for (String d : direcciones) {
            int i = d.lastIndexOf(':');
            if (i <= 0) throw new IllegalArgumentException("controller debe ser host:puerto: " + d);
            enlaces.add(new Enlace(d.substring(0, i), Integer.parseInt(d.substring(i + 1))));
        }
    }

    public void iniciar() {
        for (Enlace e : enlaces) {
            Thread t = new Thread(e::correr, "ia-" + e.nombre);
            t.setDaemon(true);
            t.start();
        }
    }

    public void oyente(Oyente o) {
        oyentes.add(o);
    }

    /** Hay al menos un controller conectado y saludado. */
    public boolean disponible() {
        for (Enlace e : enlaces) if (e.conn != null) return true;
        return false;
    }

    /** Nombres de los controllers conectados ({@code idController} del saludo), para el monitor. */
    public List<String> conectados() {
        List<String> l = new ArrayList<>();
        for (Enlace e : enlaces) if (e.conn != null) l.add(e.idController + "@" + e.nombre);
        return l;
    }

    @Override
    public void close() {
        cerrado = true;
        for (Enlace e : enlaces) e.cerrar();
        timer.shutdownNow();
    }

    // ------------------------------------------------------------------ EMBED

    /**
     * Un embedding por recorte, en el mismo orden. Falla con {@link Ocupado}, {@link SinIA} (nadie respondió antes de
     * {@code plazoTotalMs}) o {@link ErrorIA}.
     */
    public CompletableFuture<float[][]> embed(byte[] sha, List<byte[]> recortes, long plazoTotalMs) {
        CompletableFuture<float[][]> res = new CompletableFuture<>();
        if (recortes.isEmpty()) {
            res.complete(new float[0][]);
            return res;
        }
        long limite = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(plazoTotalMs);
        intentarEmbed(sha, new ArrayList<>(recortes), res, limite, null, null);
        return res;
    }

    private void intentarEmbed(byte[] sha, List<byte[]> recortes, CompletableFuture<float[][]> res, long limite,
            Enlace preferido, Enlace evitar) {
        if (res.isDone()) return;
        if (System.nanoTime() - limite > 0) {
            res.completeExceptionally(new SinIA("ningún controller respondió EMBED a tiempo"));
            return;
        }
        Enlace e = elegir(preferido, evitar);
        if (e == null) {
            res.completeExceptionally(new SinIA("no hay controllers conectados"));
            return;
        }
        long reqId = reqIds.incrementAndGet();
        e.pedir(reqId, IaType.EMBED, MensajesIA.embed(reqId, sha, recortes), plazos.embedMs())
                .whenComplete((f, err) -> {
                    if (err != null) {
                        if (err instanceof ErrorIA || err instanceof TimeoutException || err instanceof IOException) {
                            intentarEmbed(sha, recortes, res, limite, null, e);
                        } else {
                            res.completeExceptionally(err);
                        }
                        return;
                    }
                    try {
                        switch (f.type) {
                            case IaType.EMBED_RESULT: {
                                MensajesIA.Resultado r = MensajesIA.embedResult(f.payload);
                                if (r.vectores().length != recortes.size()) {
                                    throw new In.Malformed(r.vectores().length + " vectores para "
                                            + recortes.size() + " recortes");
                                }
                                res.complete(r.vectores());
                                break;
                            }
                            case IaType.VERSION_NOT_LOADED:
                                despues(plazos.reintentoSinModeloMs(),
                                        () -> intentarEmbed(sha, recortes, res, limite, e, null));
                                break;
                            case IaType.BUSY:
                                res.completeExceptionally(new Ocupado());
                                break;
                            default:
                                intentarEmbed(sha, recortes, res, limite, null, e);
                        }
                    } catch (In.Malformed m) {
                        intentarEmbed(sha, recortes, res, limite, null, e);
                    }
                });
    }

    // ------------------------------------------------------------------ GET_MODEL

    /** Archivo CUBW v2 del modelo, ya comprobado contra su SHA-256. */
    public CompletableFuture<byte[]> modelo(int tipo, byte[] sha) {
        CompletableFuture<byte[]> res = new CompletableFuture<>();
        intentarModelo(tipo, sha, res, enlaces.size() * 2, null);
        return res;
    }

    private void intentarModelo(int tipo, byte[] sha, CompletableFuture<byte[]> res, int quedan, Enlace evitar) {
        if (res.isDone()) return;
        Enlace e = elegir(null, evitar);
        if (e == null || quedan <= 0) {
            res.completeExceptionally(new SinIA("ningún controller entregó el modelo"));
            return;
        }
        long reqId = reqIds.incrementAndGet();
        e.pedir(reqId, IaType.GET_MODEL, MensajesIA.getModel(reqId, tipo, sha), plazos.modeloMs())
                .whenComplete((datos, err) -> {
                    if (err == null && datos.type == ARCHIVO && MessageDigest.isEqual(sha256(datos.payload), sha)) {
                        res.complete(datos.payload);
                    } else {
                        despues(err == null ? 0 : 1000, () -> intentarModelo(tipo, sha, res, quedan - 1, e));
                    }
                });
    }

    // ------------------------------------------------------------------ TRAIN

    /** Envía {@code TRAIN} a un controller y espera su {@code TRAIN_ACK}; si no llega, al otro. */
    public CompletableFuture<MensajesIA.Ack> entrenar(long jobId, byte[] parametros) {
        CompletableFuture<MensajesIA.Ack> res = new CompletableFuture<>();
        intentarTrain(jobId, parametros, res, enlaces.size() * 2, null);
        return res;
    }

    private void intentarTrain(long jobId, byte[] p, CompletableFuture<MensajesIA.Ack> res, int quedan, Enlace evitar) {
        Enlace e = elegir(null, evitar);
        if (e == null || quedan <= 0) {
            res.completeExceptionally(new SinIA("ningún controller aceptó TRAIN " + jobId));
            return;
        }
        long reqId = reqIds.incrementAndGet();
        e.pedir(reqId, IaType.TRAIN, MensajesIA.train(reqId, jobId, p), plazos.trainMs()).whenComplete((f, err) -> {
            try {
                if (err == null && f.type == IaType.TRAIN_ACK) {
                    res.complete(MensajesIA.trainAck(f.payload));
                    return;
                }
            } catch (In.Malformed m) {
                // cuenta como falla
            }
            despues(1000, () -> intentarTrain(jobId, p, res, quedan - 1, e));
        });
    }

    // ------------------------------------------------------------------ ayudas

    /** El preferido si está conectado; si no, por turno entre los conectados, evitando {@code evitar} si hay otro. */
    private Enlace elegir(Enlace preferido, Enlace evitar) {
        if (preferido != null && preferido.conn != null) return preferido;
        List<Enlace> vivos = new ArrayList<>();
        for (Enlace e : enlaces) if (e.conn != null && e != evitar) vivos.add(e);
        if (vivos.isEmpty() && evitar != null && evitar.conn != null) return evitar;
        if (vivos.isEmpty()) return null;
        return vivos.get(Math.floorMod(turno.getAndIncrement(), vivos.size()));
    }

    private void despues(long ms, Runnable r) {
        try {
            timer.schedule(r, ms, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // cerrando
        }
    }

    static byte[] sha256(byte[] d) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(d);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tipo ficticio (no hay trama 0) con que se entrega el archivo armado de {@code GET_MODEL}. */
    private static final int ARCHIVO = 0;

    /** Petición en vuelo: la trama de respuesta, o (para {@code GET_MODEL}) el archivo armado con tipo {@link #ARCHIVO}. */
    private static final class Pendiente {
        final CompletableFuture<Frame> futuro = new CompletableFuture<>();
        ByteArrayOutputStream partes;
        long siguiente;
    }

    /** Conexión a un controller. */
    private final class Enlace {
        final String host;
        final int puerto;
        final String nombre;
        volatile Conn conn;
        volatile String idController = "?";
        final Map<Long, Pendiente> pendientes = new ConcurrentHashMap<>();

        Enlace(String host, int puerto) {
            this.host = host;
            this.puerto = puerto;
            this.nombre = host + ":" + puerto;
        }

        CompletableFuture<Frame> pedir(long reqId, int tipo, byte[] carga, long plazoMs) {
            Pendiente p = new Pendiente();
            Conn c = conn;
            if (c == null) {
                p.futuro.completeExceptionally(new IOException("sin conexión con " + nombre));
                return p.futuro;
            }
            pendientes.put(reqId, p);
            if (!c.send(tipo, carga)) {
                pendientes.remove(reqId);
                p.futuro.completeExceptionally(new IOException("conexión cerrada con " + nombre));
                return p.futuro;
            }
            despues(plazoMs, () -> {
                if (pendientes.remove(reqId) != null) {
                    p.futuro.completeExceptionally(new TimeoutException("plazo vencido en " + nombre));
                }
            });
            return p.futuro;
        }

        void correr() {
            long espera = 500;
            while (!cerrado) {
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(host, puerto), (int) plazos.conexionMs());
                    Conn c = new Conn(s, null, "ia-" + nombre);
                    try {
                        c.send(IaType.AI_HELLO, MensajesIA.hello(idInstancia, corrida));
                        s.setSoTimeout((int) Math.max(plazos.conexionMs(), 5000));
                        Frame f = c.read();
                        if (f.type != IaType.AI_WELCOME) throw new IOException("se esperaba AI_WELCOME");
                        idController = MensajesIA.welcome(f.payload).idController();
                        s.setSoTimeout(0);
                        conn = c;
                        espera = 500;
                        System.err.println("ia: conectado al controller " + idController + " en " + nombre);
                        while (!cerrado) recibir(c.read());
                    } finally {
                        conn = null;
                        c.close();
                        fallarPendientes(new IOException("se cayó la conexión con " + nombre));
                    }
                } catch (IOException e) {
                    // reintenta con espera creciente
                }
                if (cerrado) return;
                try {
                    Thread.sleep(espera);
                } catch (InterruptedException e) {
                    return;
                }
                espera = Math.min(espera * 2, 5000);
            }
        }

        private void recibir(Frame f) {
            try {
                switch (f.type) {
                    case IaType.EMBED_RESULT:
                    case IaType.VERSION_NOT_LOADED:
                    case IaType.BUSY:
                    case IaType.TRAIN_ACK:
                        completar(MensajesIA.reqId(f.payload), f);
                        break;
                    case IaType.MODEL_PART:
                        parte(MensajesIA.modelPart(f.payload));
                        break;
                    case MessageType.ERROR: {
                        In in = new In(f.payload);
                        int codigo = in.u16();
                        long reqId = in.u64();
                        String msg = in.str();
                        Pendiente p = pendientes.remove(reqId);
                        if (p != null) p.futuro.completeExceptionally(new ErrorIA(codigo, msg));
                        break;
                    }
                    case IaType.TRAIN_STATUS: {
                        MensajesIA.EstadoEntrenamiento e = MensajesIA.trainStatus(f.payload);
                        for (Oyente o : oyentes) o.estadoEntrenamiento(e);
                        break;
                    }
                    case IaType.MODEL_READY: {
                        MensajesIA.ModeloListo m = MensajesIA.modelReady(f.payload);
                        for (Oyente o : oyentes) o.modeloListo(m);
                        break;
                    }
                    default:
                        break; // tipos desconocidos se ignoran (§1)
                }
            } catch (In.Malformed m) {
                System.err.println("ia: trama mal formada de " + nombre + ": " + m.getMessage());
            }
        }

        private void completar(long reqId, Frame f) {
            Pendiente p = pendientes.remove(reqId);
            if (p != null) p.futuro.complete(f);
        }

        private void parte(MensajesIA.Parte m) {
            Pendiente p = pendientes.get(m.reqId());
            if (p == null) return;
            if (m.parte() != p.siguiente || m.total() < 1 || m.parte() >= m.total()) {
                pendientes.remove(m.reqId());
                p.futuro.completeExceptionally(new IOException("parte " + m.parte() + " fuera de orden"));
                return;
            }
            if (p.partes == null) p.partes = new ByteArrayOutputStream();
            p.partes.writeBytes(m.datos());
            p.siguiente++;
            if (p.siguiente == m.total()) {
                pendientes.remove(m.reqId());
                p.futuro.complete(new Frame(ARCHIVO, p.partes.toByteArray()));
            }
        }

        private void fallarPendientes(IOException e) {
            for (Long k : new ArrayList<>(pendientes.keySet())) {
                Pendiente p = pendientes.remove(k);
                if (p != null) p.futuro.completeExceptionally(e);
            }
        }

        void cerrar() {
            Conn c = conn;
            if (c != null) c.close();
        }
    }
}
