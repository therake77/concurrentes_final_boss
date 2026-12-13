package mainserver.node;

import mainserver.wire.WireWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;
import java.util.zip.CRC32;

/**
 * WAL común (docs/wal.md): cabecera, registros con CRC32, lectura con truncado de la cola dañada y escritura
 * agrupada desde <b>un solo hilo escritor</b>. Qué registros existen lo fija cada algoritmo.
 */
public final class Wal implements AutoCloseable {
    public static final int KIT = 0, RAFT = 1, VR = 2, TENDERMINT = 3, NARWHAL = 4, HOTSTUFF = 5;  // RAFT: reservado (D-5)
    public static final int FORMAT_VERSION = 1;
    public static final int MAX_RECORD = 2097152;
    static final byte[] MAGIC = {'D', 'O', 'G', 'W'};

    /** La cabecera no es válida o no coincide con los argumentos: el nodo aborta (wal.md §2). */
    public static final class WalException extends Exception {
        private static final long serialVersionUID = 1L;

        public WalException(String msg) {
            super(msg);
        }
    }

    /** Un registro leído: {@code tipo} y {@code carga}. */
    public static final class Record {
        public final int type;
        public final byte[] payload;

        public Record(int type, byte[] payload) {
            this.type = type;
            this.payload = payload;
        }
    }

    /** Cabecera leída. */
    public static final class Header {
        public final int version, algorithm, nodeId;
        public final String run;
        public final int length;

        Header(int version, int algorithm, int nodeId, String run, int length) {
            this.version = version;
            this.algorithm = algorithm;
            this.nodeId = nodeId;
            this.run = run;
            this.length = length;
        }
    }

    /** Resultado de leer un archivo: cabecera, registros válidos y dónde termina lo válido. */
    public static final class Contents {
        public final Header header;
        public final List<Record> records;
        public final long validEnd;
        public final long fileSize;

        Contents(Header header, List<Record> records, long validEnd, long fileSize) {
            this.header = header;
            this.records = records;
            this.validEnd = validEnd;
            this.fileSize = fileSize;
        }
    }

    private final Path path;
    private final FileChannel ch;
    private final List<Record> loaded;
    private final Consumer<String> log;
    private final LinkedBlockingQueue<Pending> queue = new LinkedBlockingQueue<>();
    private final Thread writer;
    private volatile boolean closed;
    private boolean created;

    private static final class Pending {
        final byte[] bytes;
        final boolean sync;
        final CompletableFuture<Void> done = new CompletableFuture<>();

        Pending(byte[] bytes, boolean sync) {
            this.bytes = bytes;
            this.sync = sync;
        }
    }

    private Wal(Path path, FileChannel ch, List<Record> loaded, Consumer<String> log) {
        this.path = path;
        this.ch = ch;
        this.loaded = Collections.unmodifiableList(loaded);
        this.log = log;
        this.writer = new Thread(this::writeLoop, "wal-escritor");
        writer.setDaemon(true);
        writer.start();
    }

    /** Ruta del WAL de un nodo: {@code <data>/<corrida>/nodo-<id>-<algoritmo>.wal} (wal.md §1). */
    public static Path pathFor(Path dataDir, String run, int id, String algorithmName) {
        return dataDir.resolve(run).resolve("nodo-" + id + "-" + algorithmName + ".wal");
    }

    /**
     * Abre el WAL del nodo, o lo crea si no existe (con {@code .wal.tmp} y renombrado atómico). Valida la cabecera
     * contra los argumentos, lee los registros y trunca la cola dañada.
     */
    public static Wal open(Path path, int algorithm, int nodeId, String run, Consumer<String> log)
            throws WalException, IOException {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        boolean created = !Files.exists(path);
        if (created) {
            // INTERPRETACIÓN #6: un .tmp sin .wal se borra y se crea de nuevo (wal.md §2). Si existen los dos, el
            // .tmp es un resto de una creación anterior que ya terminó: también se borra.
            Files.createDirectories(path.toAbsolutePath().getParent());
            Files.deleteIfExists(tmp);
            byte[] header = header(algorithm, nodeId, run);
            try (FileChannel t = FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                writeFully(t, header);
                t.force(true);
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE);
            fsyncDir(path.toAbsolutePath().getParent());
        } else {
            Files.deleteIfExists(tmp);
        }
        byte[] data = Files.readAllBytes(path);
        Contents c = parse(data);
        Header h = c.header;
        if (h.algorithm != algorithm)
            throw new WalException("el WAL " + path + " es del algoritmo " + algoName(h.algorithm) + " y yo corro "
                    + algoName(algorithm));
        if (h.nodeId != nodeId)
            throw new WalException("el WAL " + path + " es del nodo " + h.nodeId + " y yo soy el " + nodeId);
        if (!h.run.equals(run))
            throw new WalException("el WAL " + path + " es de la corrida «" + h.run + "» y yo corro «" + run + "»");
        FileChannel ch = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
        if (c.validEnd < c.fileSize) {
            log.accept("WAL: se descartan " + (c.fileSize - c.validEnd) + " bytes de cola dañada en " + path);
            ch.truncate(c.validEnd);
            ch.force(true);
        }
        ch.position(c.validEnd);
        Wal w = new Wal(path, ch, new ArrayList<>(c.records), log);
        w.created = created;
        return w;
    }

    /** {@code true} si este proceso creó el WAL (corrida nueva); {@code false} si se reabrió uno existente. */
    public boolean created() {
        return created;
    }

    /** Lee un WAL sin modificarlo (para {@code --replay}). */
    public static Contents read(Path path) throws WalException, IOException {
        return parse(Files.readAllBytes(path));
    }

    /** Separa cabecera y registros. La cola dañada no se incluye ({@link Contents#validEnd}). */
    public static Contents parse(byte[] data) throws WalException {
        Header h = parseHeader(data);
        List<Record> recs = new ArrayList<>();
        int pos = h.length;
        while (true) {
            if (data.length - pos < 4) break;
            long len = u32(data, pos);
            if (len < 1 || len > MAX_RECORD) break;
            if (data.length - pos < len + 8) break;
            CRC32 crc = new CRC32();
            crc.update(data, pos, (int) (4 + len));
            long stored = u32(data, pos + 4 + (int) len);
            if (crc.getValue() != stored) break;
            int type = data[pos + 4] & 0xFF;
            byte[] payload = Arrays.copyOfRange(data, pos + 5, pos + 4 + (int) len);
            recs.add(new Record(type, payload));
            pos += 4 + (int) len + 4;
        }
        return new Contents(h, recs, pos, data.length);
    }

    static Header parseHeader(byte[] data) throws WalException {
        if (data.length < 4 || !Arrays.equals(Arrays.copyOf(data, 4), MAGIC))
            throw new WalException("el archivo no es un WAL (magia inválida)");
        if (data.length < 4 + 2 + 1 + 1 + 2 + 4) throw new WalException("cabecera del WAL truncada");
        int version = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        int alg = data[6] & 0xFF;
        int id = data[7] & 0xFF;
        int runLen = ((data[8] & 0xFF) << 8) | (data[9] & 0xFF);
        int end = 10 + runLen;
        if (data.length < end + 4) throw new WalException("cabecera del WAL truncada");
        CRC32 crc = new CRC32();
        crc.update(data, 0, end);
        if (crc.getValue() != u32(data, end)) throw new WalException("CRC de la cabecera del WAL inválido");
        if (version != FORMAT_VERSION)
            throw new WalException("versión de formato del WAL desconocida: " + version);
        String run = new String(data, 10, runLen, StandardCharsets.UTF_8);
        return new Header(version, alg, id, run, end + 4);
    }

    /** Bytes de la cabecera (wal.md §2). */
    public static byte[] header(int algorithm, int nodeId, String run) {
        byte[] body = new WireWriter().raw(MAGIC).u16(FORMAT_VERSION).u8(algorithm).u8(nodeId).str(run).toBytes();
        CRC32 crc = new CRC32();
        crc.update(body);
        return new WireWriter().raw(body).u32(crc.getValue()).toBytes();
    }

    /** Bytes de un registro (wal.md §3). */
    public static byte[] record(int type, byte[] payload) {
        byte[] head = new WireWriter().u32(1L + payload.length).u8(type).raw(payload).toBytes();
        CRC32 crc = new CRC32();
        crc.update(head);
        return new WireWriter().raw(head).u32(crc.getValue()).toBytes();
    }

    /** Registros leídos al abrir (después de truncar la cola dañada). */
    public List<Record> records() {
        return loaded;
    }

    public Path path() {
        return path;
    }

    /**
     * Agrega un registro. El futuro termina cuando el registro es durable (escrito y con {@code fsync}) si
     * {@code sync}; si no, cuando está escrito. Los registros se escriben en el orden en que se encolan.
     */
    public CompletableFuture<Void> append(int type, byte[] payload, boolean sync) {
        if (1L + payload.length > MAX_RECORD) throw new IllegalArgumentException("registro demasiado grande");
        Pending p = new Pending(record(type, payload), sync);
        if (closed) {
            p.done.completeExceptionally(new IOException("WAL cerrado"));
            return p.done;
        }
        queue.add(p);
        return p.done;
    }

    private void writeLoop() {
        List<Pending> batch = new ArrayList<>();
        while (!closed) {
            try {
                batch.clear();
                batch.add(queue.take());
                queue.drainTo(batch);
                boolean sync = false;
                for (Pending p : batch) {
                    writeFully(ch, p.bytes);
                    sync |= p.sync;
                }
                if (sync) ch.force(false);
                for (Pending p : batch) p.done.complete(null);
            } catch (InterruptedException e) {
                return;
            } catch (IOException e) {
                log.accept("WAL: error de escritura: " + e);
                for (Pending p : batch) p.done.completeExceptionally(e);
                // Sin durabilidad no se puede seguir con seguridad.
                Main.abort("no se pudo escribir el WAL " + path + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        writer.interrupt();
        try {
            ch.close();
        } catch (IOException ignored) {
            // cerrando
        }
    }

    static String algoName(int alg) {
        switch (alg) {
            case KIT: return "kit";
            case RAFT: return "raft";
            case VR: return "vr";
            case TENDERMINT: return "tendermint";
            case NARWHAL: return "narwhal";
            case HOTSTUFF: return "hotstuff";
            default: return "desconocido (" + alg + ")";
        }
    }

    private static long u32(byte[] d, int p) {
        return ((long) (d[p] & 0xFF) << 24) | ((d[p + 1] & 0xFF) << 16) | ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
    }

    private static void writeFully(FileChannel ch, byte[] b) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(b);
        while (buf.hasRemaining()) ch.write(buf);
    }

    private static void fsyncDir(Path dir) {
        // En Linux y macOS se puede hacer fsync de un directorio para que el renombrado sea durable; en Windows
        // abrir un directorio falla y no hace falta.
        try (FileChannel d = FileChannel.open(dir, StandardOpenOption.READ)) {
            d.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // no soportado en esta plataforma
        }
    }
}
