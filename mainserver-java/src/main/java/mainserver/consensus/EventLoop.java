package mainserver.consensus;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Un solo hilo que ejecuta, en orden, todo lo que toca el estado de un motor: tramas, plazos, propuestas y avisos de
 * durabilidad. Así el motor no necesita candados y nunca bloquea un hilo de red.
 */
public final class EventLoop implements AutoCloseable {
    private final ScheduledThreadPoolExecutor exec;
    private final Consumer<String> log;
    private volatile Thread thread;

    public EventLoop(String name, Consumer<String> log) {
        this.log = log;
        this.exec = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            thread = t;
            return t;
        });
        exec.setRemoveOnCancelPolicy(true);
    }

    /** Encola una tarea. Las excepciones se anotan y no matan el hilo. */
    public void execute(Runnable r) {
        if (exec.isShutdown()) return;
        try {
            exec.execute(wrap(r));
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // cerrando
        }
    }

    /** Programa una tarea dentro de {@code delayMs}; devuelve el plazo para cancelarlo. */
    public ScheduledFuture<?> schedule(Runnable r, long delayMs) {
        if (exec.isShutdown()) return null;
        try {
            return exec.schedule(wrap(r), Math.max(0, delayMs), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return null;
        }
    }

    public boolean inLoop() {
        return Thread.currentThread() == thread;
    }

    private Runnable wrap(Runnable r) {
        return () -> {
            try {
                r.run();
            } catch (Throwable t) {
                log.accept("error en el hilo del motor: " + t);
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                log.accept(sw.toString());
            }
        };
    }

    public static void cancel(ScheduledFuture<?> f) {
        if (f != null) f.cancel(false);
    }

    @Override
    public void close() {
        exec.shutdownNow();
    }
}
