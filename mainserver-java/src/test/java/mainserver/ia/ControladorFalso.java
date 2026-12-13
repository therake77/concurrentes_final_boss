package mainserver.ia;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import mainserver.node.Conn;
import mainserver.node.In;
import mainserver.wire.Frame;
import mainserver.wire.IaType;
import mainserver.wire.WireWriter;

/**
 * {@code AIController} de mentira para las pruebas (interfaces.md §3): saluda, responde {@code EMBED} con vectores
 * deterministas (uno por recorte: 1 en la componente {@code recorte[0] mod 128}), entrega modelos por partes y
 * acepta {@code TRAIN}. Se le puede pedir que conteste {@code VERSION_NOT_LOADED} las primeras veces, {@code BUSY}
 * o que no conteste.
 *
 * <p>Hilos: {@code falso-accept} y un lector por conexión (daemon). Estado compartido en atómicos y mapas
 * concurrentes.
 */
public final class ControladorFalso implements AutoCloseable {
    public enum Modo { NORMAL, OCUPADO, MUDO }

    public final String id;
    private final ServerSocket server;
    public volatile Modo modo = Modo.NORMAL;
    public final AtomicInteger sinCargarRestantes = new AtomicInteger();
    public final AtomicInteger embeds = new AtomicInteger();
    public final AtomicInteger trains = new AtomicInteger();
    public final Map<String, byte[]> modelos = new ConcurrentHashMap<>();
    public volatile int largoParte = 900_000;
    private final List<Conn> conexiones = new CopyOnWriteArrayList<>();

    public ControladorFalso(String id) throws IOException {
        this.id = id;
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(this::aceptar, "falso-accept-" + id);
        t.setDaemon(true);
        t.start();
    }

    public String direccion() {
        return "127.0.0.1:" + server.getLocalPort();
    }

    /** Envía {@code MODEL_READY} a todas las conexiones. */
    public void modeloListo(long jobId, int tipo, byte[] sha) {
        byte[] carga = new WireWriter().u64(jobId).u8(tipo).bytes(sha).toBytes();
        for (Conn c : conexiones) c.send(IaType.MODEL_READY, carga);
    }

    public static float[] vector(byte[] recorte) {
        float[] v = new float[MensajesIA.DIM];
        v[(recorte[0] & 0xFF) % MensajesIA.DIM] = 1f;
        return v;
    }

    private void aceptar() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                Conn c = new Conn(s, null, "falso-" + id);
                conexiones.add(c);
                Thread t = new Thread(() -> atender(c), "falso-lector-" + id);
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void atender(Conn c) {
        try {
            while (true) {
                Frame f = c.read();
                In in = new In(f.payload);
                switch (f.type) {
                    case IaType.AI_HELLO:
                        c.send(IaType.AI_WELCOME, new WireWriter().str(id).u16(1).u16(1).toBytes());
                        break;
                    case IaType.EMBED: {
                        embeds.incrementAndGet();
                        long reqId = in.u64();
                        byte[] sha = in.bytes();
                        int n = in.u16();
                        if (modo == Modo.MUDO) break;
                        if (modo == Modo.OCUPADO) {
                            c.send(IaType.BUSY, new WireWriter().u64(reqId).toBytes());
                            break;
                        }
                        if (sinCargarRestantes.getAndDecrement() > 0) {
                            c.send(IaType.VERSION_NOT_LOADED, new WireWriter().u64(reqId).bytes(sha).toBytes());
                            break;
                        }
                        WireWriter w = new WireWriter().u64(reqId).bytes(sha).u16(n);
                        for (int i = 0; i < n; i++) {
                            float[] v = vector(in.bytes());
                            w.u32(v.length);
                            for (float x : v) w.u32(Float.floatToIntBits(x));
                        }
                        c.send(IaType.EMBED_RESULT, w.toBytes());
                        break;
                    }
                    case IaType.GET_MODEL: {
                        long reqId = in.u64();
                        int tipo = in.u8();
                        byte[] sha = in.bytes();
                        byte[] m = modelos.get(mainserver.node.Hex.of(sha));
                        if (m == null || modo == Modo.MUDO) {
                            if (m == null) c.send(0x01, new WireWriter().u16(10).u64(reqId).str("no está").toBytes());
                            break;
                        }
                        int total = Math.max(1, (m.length + largoParte - 1) / largoParte);
                        for (int p = 0; p < total; p++) {
                            byte[] d = Arrays.copyOfRange(m, p * largoParte, Math.min(m.length, (p + 1) * largoParte));
                            c.send(IaType.MODEL_PART, new WireWriter().u64(reqId).u8(tipo).bytes(sha).u32(p).u32(total)
                                    .bytes(d).toBytes());
                        }
                        break;
                    }
                    case IaType.TRAIN: {
                        trains.incrementAndGet();
                        long reqId = in.u64();
                        long job = in.u64();
                        if (modo != Modo.MUDO) c.send(IaType.TRAIN_ACK, new WireWriter().u64(reqId).u64(job).u8(0).toBytes());
                        break;
                    }
                    default:
                        break;
                }
            }
        } catch (IOException e) {
            // cerrada
        } finally {
            conexiones.remove(c);
            c.close();
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        for (Conn c : conexiones) c.close();
    }
}
