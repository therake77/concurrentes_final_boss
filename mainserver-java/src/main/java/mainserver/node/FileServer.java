package mainserver.node;

import mainserver.config.ClusterConfig;
import mainserver.wire.FileType;
import mainserver.wire.Frame;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Puerto de archivos (archivos.md): almacén de trozos, {@code FILE_PUT} con {@code W} copias, {@code FILE_GET} con
 * {@code FILE_FETCH} a todos, copias de fondo de los trozos de los manifiestos y recolector de huérfanos.
 */
public final class FileServer {
    static final int MAX_CHUNK = 262144;

    private final Node node;
    private final ServerSocket server;
    private final long putTimeout, fetchTimeout, retryInterval, orphanTtl, gcInterval;
    private final int w;
    private ChunkStore store;
    private final ScheduledExecutorService timers = Executors.newScheduledThreadPool(1, r -> {
        Thread t = new Thread(r, "archivos-plazos");
        t.setDaemon(true);
        return t;
    });
    /** Conectar y enviar a los pares, sin bloquear el hilo de los plazos. */
    private final java.util.concurrent.ExecutorService io = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "archivos-io");
        t.setDaemon(true);
        return t;
    });
    private final LinkedBlockingQueue<String> background = new LinkedBlockingQueue<>();
    private final Map<Integer, PeerLink> links = new ConcurrentHashMap<>();
    private int counter;

    FileServer(Node node, ServerSocket server) throws IOException {
        this.node = node;
        this.server = server;
        this.putTimeout = node.cfg.getLong("files.put.timeout", 5000);
        this.fetchTimeout = node.cfg.getLong("files.fetch.timeout", 3000);
        this.retryInterval = node.cfg.getLong("files.retry.interval", 30000);
        this.orphanTtl = node.cfg.getLong("files.orphan.ttl", 3600000);
        this.gcInterval = node.cfg.getLong("files.gc.interval", 600000);
        this.w = node.ids.length / 2 + 1;
    }

    /** Se llama después de reconstruir el estado desde el WAL (§8 y §9). */
    void start() throws IOException {
        store = new ChunkStore(node.dataDir.resolve(node.run).resolve("trozos-" + node.self));
        node.applier.setBlobsHook(this::onBlobs);
        for (String id : node.sm.chunkIds()) if (!store.has(id)) background.add(id);
        Thread bg = new Thread(this::backgroundLoop, "archivos-fondo");
        bg.setDaemon(true);
        bg.start();
        timers.scheduleWithFixedDelay(this::collect, gcInterval, gcInterval, TimeUnit.MILLISECONDS);
        Thread t = new Thread(this::acceptLoop, "archivos-accept");
        t.setDaemon(true);
        t.start();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                Conn c = new Conn(s, node.counters, "archivos-" + (++counter));
                Thread t = new Thread(() -> serve(c), "lector-" + c);
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private void serve(Conn c) {
        try {
            while (true) {
                Frame f = c.read();
                if (node.handleGeneral(c, f)) continue;
                switch (f.type) {
                    case FileType.FILE_PUT: put(c, f.payload); break;
                    case FileType.FILE_GET: get(c, f.payload); break;
                    case FileType.FILE_REPLICATE: replicate(c, f.payload); break;
                    case FileType.FILE_FETCH: fetch(c, f.payload); break;
                    default: break;                             // tipos desconocidos: se ignoran
                }
            }
        } catch (IOException e) {
            // cerrada
        } finally {
            c.close();
        }
    }

    // ------------------------------------------------------------------ validación (§4.3)

    /** Petición con reqId, idTrozo y (si {@code withData}) datos ya validados; o {@code null} si respondió ERROR 1. */
    private Object[] parse(Conn c, byte[] payload, boolean withData) {
        long reqId = 0;
        try {
            In in = new In(payload);
            reqId = in.u64();
            byte[] id = in.bytes();
            byte[] data = withData ? in.bytes() : null;
            if (id.length != 32) throw new In.Malformed("idTrozo debe medir 32 bytes");
            if (withData) {
                if (data.length < 1 || data.length > MAX_CHUNK) throw new In.Malformed("datos de 1 a 262144 bytes");
                if (!MessageDigest.isEqual(Hashes.sha256(data), id)) throw new In.Malformed("SHA-256 ≠ idTrozo");
            }
            return new Object[] {reqId, id, data};
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, reqId, "petición mal formada: " + m.getMessage()));
            return null;
        }
    }

    // ------------------------------------------------------------------ FILE_PUT (§6)

    private void put(Conn c, byte[] payload) {
        Object[] p = parse(c, payload, true);
        if (p == null) return;
        long reqId = (Long) p[0];
        byte[] id = (byte[]) p[1];
        byte[] data = (byte[]) p[2];
        try {
            store.put(Hex.of(id), data);
        } catch (IOException e) {
            c.send(MessageType.ERROR, Node.error(99, reqId, "no se pudo guardar el trozo: " + e.getMessage()));
            return;
        }
        AtomicInteger copies = new AtomicInteger(1);
        AtomicBoolean answered = new AtomicBoolean();
        Runnable check = () -> {
            int k = copies.get();
            if (k >= w && answered.compareAndSet(false, true))
                c.send(FileType.FILE_PUT_OK, new WireWriter().u64(reqId).u8(k).toBytes());
        };
        check.run();
        byte[] body = new WireWriter().bytes(id).bytes(data).toBytes();
        for (int peer : node.ids) {
            if (peer == node.self) continue;
            link(peer).request(FileType.FILE_REPLICATE, body).thenAccept(f -> {
                if (f.type == FileType.FILE_REPLICATE_OK) {
                    copies.incrementAndGet();
                    check.run();
                }
            });
        }
        timers.schedule(() -> {
            if (answered.compareAndSet(false, true))
                c.send(MessageType.ERROR, Node.error(5, reqId, "no se juntaron " + w + " copias"));
        }, putTimeout, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------------ uso interno del nodo

    /**
     * Guarda un blob como lo haría un {@code FILE_PUT} recibido (archivos.md §6): copia local y réplica a los pares.
     * Termina con el SHA-256 al juntar {@code W} copias, o falla al vencer el plazo de {@code files.put.timeout}.
     * Lo usan el pipeline de cámaras (frames) y el alta (recortes).
     */
    public CompletableFuture<byte[]> guardar(byte[] data) {
        CompletableFuture<byte[]> res = new CompletableFuture<>();
        if (data.length < 1 || data.length > MAX_CHUNK) {
            res.completeExceptionally(new IllegalArgumentException("blob de " + data.length + " bytes; máximo " + MAX_CHUNK));
            return res;
        }
        byte[] id = Hashes.sha256(data);
        try {
            store.put(Hex.of(id), data);
        } catch (IOException e) {
            res.completeExceptionally(e);
            return res;
        }
        AtomicInteger copies = new AtomicInteger(1);
        if (copies.get() >= w) res.complete(id);
        byte[] body = new WireWriter().bytes(id).bytes(data).toBytes();
        for (int peer : node.ids) {
            if (peer == node.self) continue;
            link(peer).request(FileType.FILE_REPLICATE, body).thenAccept(f -> {
                if (f.type == FileType.FILE_REPLICATE_OK && copies.incrementAndGet() >= w) res.complete(id);
            });
        }
        timers.schedule(() -> res.completeExceptionally(new IOException("no se juntaron " + w + " copias")),
                putTimeout, TimeUnit.MILLISECONDS);
        return res;
    }

    /** Lee un blob: el local o, si falta, el primero que responda entre los pares ({@code null} si nadie lo tiene). */
    public CompletableFuture<byte[]> leer(byte[] id) {
        byte[] local = store.get(Hex.of(id));
        return local != null ? CompletableFuture.completedFuture(local) : fetchFromPeers(id);
    }

    private void replicate(Conn c, byte[] payload) {
        Object[] p = parse(c, payload, true);
        if (p == null) return;
        long reqId = (Long) p[0];
        try {
            store.put(Hex.of((byte[]) p[1]), (byte[]) p[2]);
            c.send(FileType.FILE_REPLICATE_OK, new WireWriter().u64(reqId).toBytes());
        } catch (IOException e) {
            c.send(MessageType.ERROR, Node.error(99, reqId, "no se pudo guardar el trozo: " + e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ FILE_GET y FILE_FETCH (§8)

    private void get(Conn c, byte[] payload) {
        Object[] p = parse(c, payload, false);
        if (p == null) return;
        long reqId = (Long) p[0];
        byte[] id = (byte[]) p[1];
        byte[] local = store.get(Hex.of(id));
        if (local != null) {
            c.send(FileType.FILE_DATA, new WireWriter().u64(reqId).bytes(id).bytes(local).toBytes());
            return;
        }
        fetchFromPeers(id).thenAccept(data -> {
            if (data != null) {
                c.send(FileType.FILE_DATA, new WireWriter().u64(reqId).bytes(id).bytes(data).toBytes());
            } else {
                c.send(MessageType.ERROR, Node.error(10, reqId, Applier.errorText(10)));
            }
        });
    }

    private void fetch(Conn c, byte[] payload) {
        Object[] p = parse(c, payload, false);
        if (p == null) return;
        long reqId = (Long) p[0];
        byte[] data = store.get(Hex.of((byte[]) p[1]));
        c.send(FileType.FILE_FETCH_RESP, new WireWriter().u64(reqId).u8(data != null ? 1 : 0)
                .bytes(data != null ? data : new byte[0]).toBytes());
    }

    /**
     * {@code FILE_FETCH} a todos los demás a la vez, con un solo plazo. Termina con los datos de la primera respuesta
     * válida (ya guardados), o {@code null} si todos dijeron que no o venció el plazo.
     */
    private CompletableFuture<byte[]> fetchFromPeers(byte[] id) {
        CompletableFuture<byte[]> result = new CompletableFuture<>();
        String hex = Hex.of(id);
        int peers = node.ids.length - 1;
        AtomicInteger negatives = new AtomicInteger();
        byte[] body = new WireWriter().bytes(id).toBytes();
        for (int peer : node.ids) {
            if (peer == node.self) continue;
            link(peer).request(FileType.FILE_FETCH, body).whenComplete((f, err) -> {
                byte[] data = null;
                if (err == null && f.type == FileType.FILE_FETCH_RESP) {
                    try {
                        In in = new In(f.payload);
                        in.u64();
                        int found = in.u8();
                        byte[] d = in.bytes();
                        if (found == 1 && MessageDigest.isEqual(Hashes.sha256(d), id)) data = d;
                    } catch (In.Malformed ignored) {
                        // respuesta inválida: cuenta como «no»
                    }
                }
                if (data != null) {
                    if (!result.isDone()) {
                        try {
                            store.put(hex, data);
                        } catch (IOException e) {
                            Node.log("archivos: no se pudo guardar el trozo traído: " + e.getMessage());
                        }
                        result.complete(data);
                    }
                } else if (negatives.incrementAndGet() == peers) {
                    result.complete(null);
                }
            });
        }
        if (peers == 0) result.complete(null);
        timers.schedule(() -> result.complete(null), fetchTimeout, TimeUnit.MILLISECONDS);
        return result;
    }

    // ------------------------------------------------------------------ copias de fondo (§8)

    /**
     * Lo llama el aplicador con los blobs que el log empieza a referenciar: solo encola los que falten, nunca los
     * trae en ese hilo.
     */
    private void onBlobs(java.util.List<String> ids) {
        for (String id : ids) if (!store.has(id)) background.add(id);
    }

    private void backgroundLoop() {
        while (true) {
            try {
                String id = background.take();
                if (store.has(id) || !node.sm.hasChunk(id)) continue;
                byte[] data = fetchFromPeers(Hex.parse(id)).get();
                if (data == null) {
                    timers.schedule(() -> background.add(id), retryInterval, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                Node.log("archivos: error en las copias de fondo: " + e);
            }
        }
    }

    // ------------------------------------------------------------------ huérfanos (§9)

    private void collect() {
        try {
            long now = System.currentTimeMillis();
            for (String id : store.ids()) {
                Long t = store.arrival(id);
                if (t != null && now - t > orphanTtl && !node.sm.hasChunk(id)) store.delete(id);
            }
        } catch (RuntimeException e) {
            Node.log("archivos: error en el recolector: " + e);
        }
    }

    // ------------------------------------------------------------------ conexiones a los pares

    private PeerLink link(int peer) {
        return links.computeIfAbsent(peer, PeerLink::new);
    }

    /** Conexión al puerto de archivos de un par, abierta cuando hace falta y reabierta si se cae (§4.2). */
    private final class PeerLink {
        final int peer;
        final AtomicLong reqIds = new AtomicLong();
        final Map<Long, CompletableFuture<Frame>> pending = new ConcurrentHashMap<>();
        private Conn conn;

        PeerLink(int peer) {
            this.peer = peer;
        }

        CompletableFuture<Frame> request(int type, byte[] body) {
            long reqId = reqIds.incrementAndGet();
            CompletableFuture<Frame> f = new CompletableFuture<>();
            pending.put(reqId, f);
            f.whenComplete((x, e) -> pending.remove(reqId));
            io.execute(() -> {
                Conn c = connection();
                if (c == null || !c.send(type, new WireWriter().u64(reqId).raw(body).toBytes()))
                    f.completeExceptionally(new IOException("sin conexión con el nodo " + peer));
            });
            return f;
        }

        private synchronized Conn connection() {
            if (conn != null && !conn.isClosed()) return conn;
            ClusterConfig.NodeAddress a = node.cfg.node(peer);
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(a.host, a.filesPort), 1000);
                Conn c = new Conn(s, node.counters, "archivos-par-" + peer);
                conn = c;
                Thread t = new Thread(() -> readLoop(c), "lector-archivos-par-" + peer);
                t.setDaemon(true);
                t.start();
                return c;
            } catch (IOException e) {
                return null;
            }
        }

        private void readLoop(Conn c) {
            try {
                while (true) {
                    Frame f = c.read();
                    if (f.payload.length < 8 && f.type != MessageType.ERROR) continue;
                    long reqId;
                    if (f.type == MessageType.ERROR) {
                        In in = new In(f.payload);
                        in.u16();
                        reqId = in.u64();
                    } else {
                        reqId = new In(f.payload).u64();
                    }
                    CompletableFuture<Frame> fut = pending.get(reqId);
                    if (fut != null) fut.complete(f);
                }
            } catch (IOException e) {
                // se cayó: lo pendiente falla y la próxima petición reabre
            } finally {
                c.close();
                for (CompletableFuture<Frame> fut : new ArrayList<>(pending.values()))
                    fut.completeExceptionally(new IOException("se cayó la conexión con el nodo " + peer));
            }
        }
    }
}
