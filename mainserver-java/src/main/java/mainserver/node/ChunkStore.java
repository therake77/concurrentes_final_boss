package mainserver.node;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * Almacén de trozos (archivos.md §5): {@code <data>/<corrida>/trozos-<id>/<idTrozo>}, escritura con
 * {@code .tmp} + {@code fsync} + renombrado, hash verificado al leer y hora de llegada en memoria.
 */
final class ChunkStore {
    static final Pattern NAME = Pattern.compile("[0-9a-f]{64}");

    private final Path dir;
    /** idTrozo en hex → hora de llegada (reloj local, ms). */
    private final Map<String, Long> present = new ConcurrentHashMap<>();

    ChunkStore(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir);
        long now = System.currentTimeMillis();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                if (n.endsWith(".tmp")) {
                    Files.deleteIfExists(p);
                } else if (NAME.matcher(n).matches()) {
                    present.put(n, now);
                }
            }
        }
    }

    boolean has(String id) {
        return present.containsKey(id);
    }

    List<String> ids() {
        return new ArrayList<>(present.keySet());
    }

    Long arrival(String id) {
        return present.get(id);
    }

    /** Guarda un trozo ya validado. Si ya estaba, solo renueva la hora de llegada. Vuelve después del fsync. */
    void put(String id, byte[] data) throws IOException {
        Path target = dir.resolve(id);
        if (present.containsKey(id) && Files.exists(target)) {
            present.put(id, System.currentTimeMillis());
            return;
        }
        Path tmp = dir.resolve(id + "." + Long.toHexString(ThreadLocalRandom.current().nextLong()) + ".tmp");
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer b = ByteBuffer.wrap(data);
            while (b.hasRemaining()) ch.write(b);
            ch.force(true);
        }
        try {
            if (Files.exists(target)) {
                Files.deleteIfExists(tmp);                      // otro hilo lo escribió antes: mismo contenido
            } else {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (FileAlreadyExistsException e) {
            Files.deleteIfExists(tmp);
        }
        present.put(id, System.currentTimeMillis());
    }

    /** Lee un trozo verificando su hash; si no coincide lo borra y devuelve {@code null}. */
    byte[] get(String id) {
        if (!present.containsKey(id)) return null;
        try {
            byte[] data = Files.readAllBytes(dir.resolve(id));
            if (!MessageDigest.isEqual(Hashes.sha256(data), Hex.parse(id))) {
                delete(id);
                return null;
            }
            return data;
        } catch (IOException e) {
            present.remove(id);
            return null;
        }
    }

    /** Borra un trozo; devuelve {@code false} si no se pudo (se reintenta en la próxima pasada). */
    boolean delete(String id) {
        try {
            Files.deleteIfExists(dir.resolve(id));
            present.remove(id);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
