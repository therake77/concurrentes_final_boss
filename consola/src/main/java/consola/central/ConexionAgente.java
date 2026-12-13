package consola.central;

import consola.protocolo.Mensaje;
import consola.protocolo.Tramas;
import java.io.IOException;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongFunction;

/**
 * Conexión de la consola con un agente: pide órdenes y correlaciona las respuestas por {@code reqId}.
 *
 * <p>Hilos: el hilo {@code consola-agente-<pc>} (de {@link Consola}) llama a {@link #leer()} y completa los futuros;
 * cualquier otro hilo puede llamar a {@link #pedir}. {@code pendientes} es un {@code ConcurrentHashMap} (sin candado
 * propio); la escritura la serializa {@link Tramas}.
 */
public final class ConexionAgente {
    public final String idPc, so;
    public final List<String> roles;
    private final Socket socket;
    private final Tramas tramas;
    private final Map<Long, CompletableFuture<Mensaje>> pendientes = new ConcurrentHashMap<>();
    private final AtomicLong siguiente = new AtomicLong(1);
    private volatile boolean cerrada;

    ConexionAgente(String idPc, String so, List<String> roles, Socket socket, Tramas tramas) {
        this.idPc = idPc;
        this.so = so;
        this.roles = List.copyOf(roles);
        this.socket = socket;
        this.tramas = tramas;
    }

    public boolean abierta() {
        return !cerrada && !socket.isClosed();
    }

    Tramas tramas() {
        return tramas;
    }

    /** Envía una petición y devuelve el futuro de su respuesta ({@code Mensaje.Error} incluido). */
    public CompletableFuture<Mensaje> pedir(LongFunction<Mensaje> construir) {
        long id = siguiente.getAndIncrement();
        CompletableFuture<Mensaje> f = new CompletableFuture<>();
        pendientes.put(id, f);
        try {
            if (cerrada) throw new IOException("agente " + idPc + " desconectado");
            tramas.escribir(construir.apply(id));
        } catch (IOException e) {
            pendientes.remove(id);
            f.completeExceptionally(e);
        }
        return f;
    }

    /** Espera la respuesta; un {@code ERROR} del agente sale como {@link ErrorRemoto}. */
    public Mensaje pedirYEsperar(LongFunction<Mensaje> construir, long timeoutMs) throws IOException {
        CompletableFuture<Mensaje> f = pedir(construir);
        try {
            Mensaje m = f.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (m instanceof Mensaje.Error e) throw new ErrorRemoto(e.codigo(), e.mensaje());
            return m;
        } catch (TimeoutException e) {
            throw new IOException("el agente " + idPc + " no respondió en " + timeoutMs + " ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrumpido");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) throw io;
            throw new IOException(e.getCause());
        }
    }

    /** Lee respuestas hasta que la conexión cae; al terminar falla todo lo pendiente. */
    void leer() {
        try {
            while (true) {
                Mensaje m = Mensaje.decodificar(tramas.leer());
                if (m == null) continue;
                CompletableFuture<Mensaje> f = pendientes.remove(m.reqId());
                if (f != null) f.complete(m);
            }
        } catch (IOException e) {
            // cerrada
        } finally {
            cerrar();
        }
    }

    void cerrar() {
        cerrada = true;
        try {
            socket.close();
        } catch (IOException ignorado) {
            // ya cerrado
        }
        IOException causa = new IOException("agente " + idPc + " desconectado");
        for (CompletableFuture<Mensaje> f : pendientes.values()) f.completeExceptionally(causa);
        pendientes.clear();
    }
}
