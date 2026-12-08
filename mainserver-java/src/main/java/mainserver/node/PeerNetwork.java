package mainserver.node;

import mainserver.config.ClusterConfig;
import mainserver.consensus.ConsensusEngine;
import mainserver.consensus.PeerTransport;
import mainserver.wire.Frame;
import mainserver.wire.HelloType;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Puerto de consenso y saludo entre nodos (protocolo-cable.md §8). Cada nodo abre una conexión a cada par y envía
 * por ella lo que inicia; las respuestas vuelven por la conexión por la que llegó la petición.
 */
public final class PeerNetwork implements PeerTransport {
    public static final int PROTOCOL_VERSION = 2;
    static final long RETRY_MS = 500;

    private final Node node;
    private final ServerSocket server;
    /** Conexión saliente ya saludada, por par. */
    private final Map<Integer, Conn> outgoing = new ConcurrentHashMap<>();
    /** Conexión entrante ya saludada, por par. */
    private final Map<Integer, Conn> incoming = new ConcurrentHashMap<>();
    /** Pares que alguna vez respondieron con un saludo coincidente a una conexión saliente. */
    private final Set<Integer> greeted = ConcurrentHashMap.newKeySet();
    private final Object activation = new Object();
    private volatile boolean active;
    private int counter;

    PeerNetwork(Node node, ServerSocket server) {
        this.node = node;
        this.server = server;
    }

    boolean isActive() {
        return active;
    }

    void start() {
        Thread a = new Thread(this::acceptLoop, "consenso-accept");
        a.setDaemon(true);
        a.start();
        for (int id : node.ids) {
            if (id == node.self) continue;
            Thread t = new Thread(() -> dialLoop(id), "saliente-" + id);
            t.setDaemon(true);
            t.start();
        }
    }

    // ------------------------------------------------------------------ envío (PeerTransport)

    @Override
    public boolean send(int peerId, int type, byte[] payload) {
        Conn c = outgoing.get(peerId);
        return c != null && c.send(type, payload);
    }

    // ------------------------------------------------------------------ saludo

    private byte[] hello() {
        return new WireWriter().u8(node.self).u8(node.algorithm).u8(PROTOCOL_VERSION).u8(active ? 1 : 0)
                .str(node.run).toBytes();
    }

    /** Saludo recibido. */
    private static final class Hello {
        final int id, algorithm, version, state;
        final String run;

        Hello(int id, int algorithm, int version, int state, String run) {
            this.id = id;
            this.algorithm = algorithm;
            this.version = version;
            this.state = state;
            this.run = run;
        }

        static Hello parse(byte[] p) throws In.Malformed {
            In in = new In(p);
            return new Hello(in.u8(), in.u8(), in.u8(), in.u8(), in.str());
        }
    }

    /** Motivo de rechazo (versión, algoritmo, corrida, en ese orden), o 0 si coincide. */
    private int mismatch(Hello h) {
        if (h.version != PROTOCOL_VERSION) return HelloType.REJECT_VERSION;
        if (h.algorithm != node.algorithm) return HelloType.REJECT_ALGORITHM;
        if (!h.run.equals(node.run)) return HelloType.REJECT_RUN;
        return 0;
    }

    private String describe(Hello h, int reason) {
        switch (reason) {
            case HelloType.REJECT_VERSION:
                return "el nodo " + h.id + " habla la versión " + h.version + " del protocolo y yo la " + PROTOCOL_VERSION;
            case HelloType.REJECT_ALGORITHM:
                return "el nodo " + h.id + " corre " + Wal.algoName(h.algorithm) + " en la corrida " + h.run + " y yo "
                        + node.algorithmName;
            default:
                return "el nodo " + h.id + " está en la corrida «" + h.run + "» y yo en «" + node.run + "»";
        }
    }

    private static String reasonName(int r) {
        switch (r) {
            case HelloType.REJECT_ALGORITHM: return "algoritmo distinto";
            case HelloType.REJECT_VERSION: return "versión distinta";
            case HelloType.REJECT_RUN: return "corrida distinta";
            default: return "motivo " + r;
        }
    }

    private boolean known(int id) {
        return id != node.self && node.cfg.node(id) != null;
    }

    // ------------------------------------------------------------------ conexiones entrantes

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                Conn c = new Conn(s, node.counters, "entrante-" + (++counter));
                Thread t = new Thread(() -> serveIncoming(c), "lector-" + c);
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private void serveIncoming(Conn c) {
        int peer = 0;
        try {
            while (true) {
                Frame f = c.read();
                if (node.handleGeneral(c, f)) continue;
                if (f.type == HelloType.NODE_HELLO && peer == 0) {
                    Hello h;
                    try {
                        h = Hello.parse(f.payload);
                    } catch (In.Malformed m) {
                        return;
                    }
                    if (!known(h.id)) return;                       // id propio o desconocido: cierra sin responder
                    int r = mismatch(h);
                    if (r != 0) {
                        String why = describe(h, r);
                        c.send(HelloType.NODE_REJECT, new WireWriter().u8(r).str(why).toBytes());
                        if (!active) {
                            c.flushAndWait(1000);
                            Main.abort(why);
                        }
                        Node.log("saludo rechazado: " + why);
                        c.closeAfterFlush();
                        return;
                    }
                    c.send(HelloType.NODE_HELLO, hello());
                    peer = h.id;
                    Conn old = incoming.put(peer, c);
                    if (old != null && old != c) {
                        // El mismo nodo volvió: se reemplaza la conexión vieja y se reabre la propia hacia él.
                        old.close();
                        Conn mine = outgoing.get(peer);
                        if (mine != null) mine.close();
                    }
                    engineConnected(peer, false);
                    continue;
                }
                if (peer != 0 && isAlgorithmFrame(f.type)) deliver(peer, f, c);
                // lo demás (tipos desconocidos, otros rangos, tramas antes del saludo) se ignora
            }
        } catch (IOException e) {
            // conexión cerrada
        } finally {
            c.close();
            if (peer != 0 && incoming.remove(peer, c)) engineDisconnected(peer, false);
        }
    }

    // ------------------------------------------------------------------ conexiones salientes

    private void dialLoop(int peer) {
        ClusterConfig.NodeAddress a = node.cfg.node(peer);
        while (true) {
            boolean deliberate = false;
            Conn c = null;
            boolean ready = false;
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(a.host, a.consensusPort), 1000);
                c = new Conn(s, node.counters, "saliente-" + peer);
                c.send(HelloType.NODE_HELLO, hello());
                while (true) {
                    Frame f = c.read();
                    if (!ready) {
                        if (f.type == HelloType.NODE_REJECT) {
                            int r = 0;
                            String why = "";
                            try {
                                In in = new In(f.payload);
                                r = in.u8();
                                why = in.str();
                            } catch (In.Malformed ignored) {
                                // sin detalle
                            }
                            String msg = "el nodo " + peer + " rechazó mi saludo (" + reasonName(r) + "): " + why;
                            if (!active) Main.abort(msg);
                            Node.log(msg);
                            break;
                        }
                        if (f.type == HelloType.NODE_HELLO) {
                            Hello h;
                            try {
                                h = Hello.parse(f.payload);
                            } catch (In.Malformed m) {
                                break;
                            }
                            int r = mismatch(h);
                            if (r != 0) {
                                String why = describe(h, r);
                                c.send(HelloType.NODE_REJECT, new WireWriter().u8(r).str(why).toBytes());
                                if (!active) {
                                    c.flushAndWait(1000);
                                    Main.abort(why);
                                }
                                Node.log("saludo rechazado: " + why);
                                break;
                            }
                            if (h.id != peer) {
                                // INTERPRETACIÓN #5: responde otro id que el marcado: se cierra y se reintenta.
                                Node.log("el puerto de consenso del nodo " + peer + " respondió como nodo " + h.id);
                                break;
                            }
                            ready = true;
                            outgoing.put(peer, c);
                            greetedBy(peer);
                            engineConnected(peer, true);
                            continue;
                        }
                        if (node.handleGeneral(c, f)) continue;
                        continue;
                    }
                    if (node.handleGeneral(c, f)) continue;
                    if (isAlgorithmFrame(f.type)) deliver(peer, f, c);
                }
            } catch (IOException e) {
                // no escucha, se cayó, o la cerramos para reabrirla
                deliberate = c != null && c.isClosed() && ready;
            } finally {
                if (c != null) c.close();
                if (ready && outgoing.remove(peer, c)) engineDisconnected(peer, true);
            }
            if (!deliberate) sleep(RETRY_MS);
        }
    }

    private void greetedBy(int peer) {
        synchronized (activation) {
            greeted.add(peer);
            // Quórum contándose: ⌊n/2⌋ + 1 nodos, o sea ⌊n/2⌋ pares (2 de 3 con 4 nodos).
            if (!active && greeted.size() >= node.ids.length / 2) {
                active = true;
                node.activate();
            }
        }
    }

    // ------------------------------------------------------------------ entrega al motor

    private boolean isAlgorithmFrame(int type) {
        int base = MessageType.algorithmBase(node.algorithm);
        return base >= 0 && type >= base && type <= base + 0x0F;
    }

    private void deliver(int peer, Frame f, Conn c) {
        if (!active) return;            // INTERPRETACIÓN #16: el motor arranca recién al pasar a activo
        ConsensusEngine e = node.engine();
        e.onPeerFrame(peer, f, c::send);
    }

    private void engineConnected(int peer, boolean out) {
        if (active) node.engine().onPeerConnected(peer, out);
    }

    private void engineDisconnected(int peer, boolean out) {
        if (active) node.engine().onPeerDisconnected(peer, out);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
