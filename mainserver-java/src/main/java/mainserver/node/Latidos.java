package mainserver.node;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import mainserver.config.ClusterConfig;
import mainserver.wire.Frame;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;

/**
 * Detección de instancias caídas para la asignación de cámaras (arquitectura.md §5, D-12, D-26):
 *
 * <ul>
 *   <li>Cada segundo envía {@code PING} al puerto de clientes de cada otra instancia. Si una que el log da por viva
 *       no responde en {@code timeoutMs} (3–5 s, mayor que el plazo de elección, §11), propone
 *       {@code INSTANCE_DOWN} con motivo 1. Los duplicados de otras instancias los ignora la máquina de estados.
 *   <li>Si el módulo de cámaras propio falla ({@code moduloSano} falso), propone {@code INSTANCE_DOWN} de sí misma con
 *       motivo 2; cuando vuelve a estar bien y el log la da por caída, propone {@code INSTANCE_UP} (también al
 *       arrancar después de una caída).
 * </ul>
 *
 * <p>Al arrancar no acusa a una instancia que todavía no respondió nunca hasta pasado {@code graciaMs}: las
 * instancias se levantan de a una. Una misma propuesta no se repite antes de {@code repetirMs}.
 *
 * <p><b>Hilos:</b> uno por otra instancia ({@code latidos-<id>}, daemon) que mantiene la conexión y el
 * {@code PING}, y {@code latidos-revisor} que decide. <b>Candados:</b> ninguno; los tiempos son mapas concurrentes.
 */
final class Latidos implements AutoCloseable {
    private final Node node;
    private final Proponedor proponedor;
    private final long timeoutMs, graciaMs, repetirMs;
    private final BooleanSupplier moduloSano;
    private final Supplier<String> motivoFalla;
    private final long arranque = System.currentTimeMillis();
    private final Map<Integer, Long> ultimoPong = new ConcurrentHashMap<>();
    private final Map<String, Long> propuestas = new ConcurrentHashMap<>();
    private final ScheduledExecutorService revisor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "latidos-revisor");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean cerrado;

    Latidos(Node node, Proponedor proponedor, long timeoutMs, long graciaMs, BooleanSupplier moduloSano,
            Supplier<String> motivoFalla) {
        this.node = node;
        this.proponedor = proponedor;
        this.timeoutMs = timeoutMs;
        this.graciaMs = graciaMs;
        this.repetirMs = Math.max(2 * timeoutMs, 5000);
        this.moduloSano = moduloSano;
        this.motivoFalla = motivoFalla;
    }

    void iniciar() {
        for (int id : node.ids) {
            if (id == node.self) continue;
            Thread t = new Thread(() -> latir(id), "latidos-" + id);
            t.setDaemon(true);
            t.start();
        }
        revisor.scheduleWithFixedDelay(this::revisar, 1000, 1000, TimeUnit.MILLISECONDS);
    }

    /** Hora del último {@code PONG} de cada instancia (para el monitor). */
    Map<Integer, Long> ultimosPong() {
        return Map.copyOf(ultimoPong);
    }

    private void latir(int id) {
        ClusterConfig.NodeAddress a = node.cfg.node(id);
        long n = 0;
        while (!cerrado) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(a.host, a.clientPort), (int) Math.min(timeoutMs, 2000));
                s.setSoTimeout((int) timeoutMs);
                Conn c = new Conn(s, null, "latidos-" + id);
                try {
                    while (!cerrado) {
                        c.send(MessageType.PING, new WireWriter().u64(++n).toBytes());
                        Frame f;
                        do {
                            f = c.read();
                        } while (f.type != MessageType.PONG);
                        ultimoPong.put(id, System.currentTimeMillis());
                        Thread.sleep(1000);
                    }
                } finally {
                    c.close();
                }
            } catch (IOException e) {
                // sin respuesta: el revisor decide con la hora del último PONG
            } catch (InterruptedException e) {
                return;
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void revisar() {
        try {
            if (!node.active()) return;
            long ahora = System.currentTimeMillis();
            MaquinaEstados sm = node.sm;
            for (int id : node.ids) {
                if (id == node.self || !sm.viva(id)) continue;
                Long ult = ultimoPong.get(id);
                boolean vencida = ult != null ? ahora - ult > timeoutMs : ahora - arranque > graciaMs;
                if (vencida) proponer(MaquinaEstados.INSTANCE_DOWN, id, 1, "la instancia " + id + " no responde");
            }
            boolean sano = moduloSano.getAsBoolean();
            if (!sano && sm.viva(node.self)) {
                proponer(MaquinaEstados.INSTANCE_DOWN, node.self, 2, "falla el módulo de cámaras: " + motivoFalla.get());
            } else if (sano && !sm.viva(node.self)) {
                proponer(MaquinaEstados.INSTANCE_UP, node.self, 0, "esta instancia vuelve");
            }
        } catch (RuntimeException e) {
            Node.log("latidos: " + e);
        }
    }

    private void proponer(int tipo, int id, int motivo, String porque) {
        String clave = tipo + "/" + id;
        long ahora = System.currentTimeMillis();
        Long previa = propuestas.get(clave);
        if (previa != null && ahora - previa < repetirMs) return;
        propuestas.put(clave, ahora);
        WireWriter w = new WireWriter().u8(id);
        if (tipo == MaquinaEstados.INSTANCE_DOWN) w.u8(motivo);
        Node.log("latidos: " + porque + "; propongo " + (tipo == MaquinaEstados.INSTANCE_DOWN ? "INSTANCE_DOWN" : "INSTANCE_UP")
                + " " + id);
        proponedor.proponer(tipo, w.toBytes()).whenComplete((a, err) -> {
            if (err != null) Node.log("latidos: la propuesta sobre la instancia " + id + " no se aplicó: " + err.getMessage());
        });
    }

    @Override
    public void close() {
        cerrado = true;
        revisor.shutdownNow();
    }
}
