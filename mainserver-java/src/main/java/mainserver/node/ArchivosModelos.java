package mainserver.node;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import mainserver.ia.ClienteIA;

/**
 * Archivos CUBW de los modelos por su SHA-256 (los pesos no pasan por el log, arquitectura.md §3): primero la caché
 * local de la instancia ({@code <data>/<corrida>/modelos-<id>/}), luego la carpeta opcional {@code detector.modelos}
 * de la configuración (para arrancar sin controllers), y si no, {@code GET_MODEL} a los controllers. Todo archivo se
 * comprueba contra su SHA-256 antes de usarlo y lo traído se guarda en la caché.
 *
 * <p><b>Hilos:</b> uno ({@code modelos-io}, daemon) para leer y escribir archivos sin frenar a quien pide.
 * <b>Candados:</b> ninguno; cada archivo se escribe con un nombre temporal y se mueve.
 */
final class ArchivosModelos {
    private final Path cache;
    private final Path extra;
    private final ClienteIA ia;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "modelos-io");
        t.setDaemon(true);
        return t;
    });

    /** @param extra carpeta {@code detector.modelos} con archivos {@code <sha hex>.cubw}, o {@code null} */
    ArchivosModelos(Path cache, Path extra, ClienteIA ia) {
        this.cache = cache;
        this.extra = extra;
        this.ia = ia;
    }

    CompletableFuture<byte[]> obtener(int tipo, byte[] sha) {
        String nombre = HexFormat.of().formatHex(sha) + ".cubw";
        CompletableFuture<byte[]> res = new CompletableFuture<>();
        io.execute(() -> {
            for (Path dir : new Path[] {cache, extra}) {
                if (dir == null) continue;
                byte[] d = leer(dir.resolve(nombre), sha);
                if (d != null) {
                    res.complete(d);
                    return;
                }
            }
            if (ia == null) {
                res.completeExceptionally(new IOException("el modelo " + nombre + " no está en la caché y no hay"
                        + " controllers configurados (ai.controller.*)"));
                return;
            }
            ia.modelo(tipo, sha).whenComplete((d, err) -> {
                if (err != null) {
                    res.completeExceptionally(err);
                    return;
                }
                io.execute(() -> guardar(nombre, d));
                res.complete(d);
            });
        });
        return res;
    }

    private static byte[] leer(Path p, byte[] sha) {
        try {
            if (!Files.isRegularFile(p)) return null;
            byte[] d = Files.readAllBytes(p);
            if (MessageDigest.isEqual(Hashes.sha256(d), sha)) return d;
            Node.log("modelos: " + p + " no coincide con su SHA-256; se ignora");
        } catch (IOException e) {
            Node.log("modelos: no se pudo leer " + p + ": " + e.getMessage());
        }
        return null;
    }

    private void guardar(String nombre, byte[] d) {
        try {
            Files.createDirectories(cache);
            Path tmp = cache.resolve(nombre + ".tmp");
            Files.write(tmp, d);
            Files.move(tmp, cache.resolve(nombre), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Node.log("modelos: no se pudo guardar " + nombre + " en la caché: " + e.getMessage());
        }
    }
}
