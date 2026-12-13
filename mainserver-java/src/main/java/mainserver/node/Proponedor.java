package mainserver.node;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import mainserver.consensus.NotLeaderException;
import mainserver.wire.Sobre;

/**
 * Entradas que propone el propio nodo ({@code DETECTION}, {@code INSTANCE_DOWN}/{@code INSTANCE_UP},
 * {@code PERSON_ADD}, {@code MODEL_ACTIVE}), con su clave de idempotencia (maquina-estados.md §1).
 *
 * <p>Origen de la instancia: {@code ms<id>-<arranqueMs>} y {@code seq} desde 1 por arranque, así un reinicio nunca
 * repite una clave (D-15). {@code ENROLL} y la activación de modelos traen su propio origen y usan
 * {@link #proponer(Sobre)}.
 *
 * <p>El resultado se conoce al <b>aplicarse</b> la entrada (no al ordenarse): se registra la espera antes de
 * proponer. Si el motor no puede ordenar (respaldo de VR), la entrada va al líder con
 * {@link mainserver.consensus.ConsensusEngine#reenviar}. Mientras no se aplique se vuelve a proponer cada
 * {@code reintentoMs} con los mismos bytes (la máquina de estados ignora los repetidos) hasta {@code plazoMs}.
 *
 * <p><b>Hilos:</b> {@code proponedor-plazos} (daemon) para reintentos y plazos. Sin candados propios: el contador es
 * atómico y las esperas las guarda el aplicador en colecciones concurrentes.
 */
public final class Proponedor {
    /** Entrada aplicada: su índice y el resultado de la máquina de estados (el de la original si era repetida). */
    public record Aplicada(long indice, int resultado) {}

    private final Node node;
    private final String origen;
    private final AtomicLong seq = new AtomicLong();
    private final long reintentoMs, plazoMs;
    private final ScheduledExecutorService plazos = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "proponedor-plazos");
        t.setDaemon(true);
        return t;
    });

    Proponedor(Node node, long arranqueMs, long reintentoMs, long plazoMs) {
        this.node = node;
        this.origen = "ms" + node.self + "-" + arranqueMs;
        this.reintentoMs = reintentoMs;
        this.plazoMs = plazoMs;
    }

    public String origen() {
        return origen;
    }

    /** Propone una entrada con el origen de la instancia y el siguiente {@code seq}. */
    public CompletableFuture<Aplicada> proponer(int tipo, byte[] cuerpo) {
        return proponer(new Sobre(tipo, origen, seq.incrementAndGet(), cuerpo));
    }

    /** Siguiente {@code seq} de la instancia, para armar un sobre propio con {@link #proponer(Sobre)}. */
    public long siguienteSeq() {
        return seq.incrementAndGet();
    }

    /** Propone un sobre ya armado (con su propia clave) y espera a que se aplique. */
    public CompletableFuture<Aplicada> proponer(Sobre s) {
        CompletableFuture<Aplicada> res = new CompletableFuture<>();
        byte[] entrada = s.codificar();
        Applier.Waiter w = node.applier.esperar(s.origen(), s.seq(),
                (resultado, indice) -> res.complete(new Aplicada(indice, resultado)));
        long limite = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(plazoMs);
        intentar(entrada, res, w, s, limite);
        return res;
    }

    private void intentar(byte[] entrada, CompletableFuture<Aplicada> res, Applier.Waiter w, Sobre s, long limite) {
        if (res.isDone()) return;
        if (System.nanoTime() - limite > 0) {
            if (node.applier.cancel(s.origen(), s.seq(), w)) {
                res.completeExceptionally(new java.util.concurrent.TimeoutException(
                        "la entrada " + s.origen() + "/" + s.seq() + " no se aplicó en " + plazoMs + " ms"));
            }
            return;
        }
        CompletableFuture<Long> f;
        try {
            f = node.engine().propose(entrada);
        } catch (RuntimeException e) {
            f = CompletableFuture.failedFuture(e);
        }
        f.whenComplete((idx, err) -> {
            if (err == null) return;
            Throwable causa = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
            if (causa instanceof NotLeaderException) node.engine().reenviar(entrada);
        });
        try {
            plazos.schedule(() -> intentar(entrada, res, w, s, limite), reintentoMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // cerrando
        }
    }
}
