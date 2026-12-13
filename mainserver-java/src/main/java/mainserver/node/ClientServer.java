package mainserver.node;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import mainserver.config.ClusterConfig;
import mainserver.consensus.NotLeaderException;
import mainserver.wire.Frame;
import mainserver.wire.MessageType;
import mainserver.wire.Sobre;
import mainserver.wire.WireWriter;

/**
 * Puerto de clientes (interfaces.md §2): {@code CLIENT_HELLO}, {@code SUBMIT} (con {@code REDIRECT}),
 * {@code HISTORY_REQ}, {@code SUBSCRIBE} y {@code EVENT}, {@code CATALOG_REQ} y las tramas generales.
 * {@code ENROLL} y {@code MODEL_ACTIVATE} los atienden {@link Altas} y {@link Activaciones} (en sus propios hilos);
 * antes de que el nodo los cree responden {@code ERROR 23}.
 *
 * <p><b>Hilos:</b> {@code clientes-accept} y un lector por conexión; las respuestas salen por la cola de escritura de
 * la conexión ({@link Conn}).
 */
final class ClientServer {
    static final int MAX_ENTRY = 1_000_000;
    static final int MAX_PAYLOAD = 1_048_576;

    private final Node node;
    private final ServerSocket server;
    private int counter;

    ClientServer(Node node, ServerSocket server) {
        this.node = node;
        this.server = server;
    }

    void start() {
        Thread t = new Thread(this::acceptLoop, "clientes-accept");
        t.setDaemon(true);
        t.start();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                Conn c = new Conn(s, null, "cliente-" + (++counter));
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
                    case MessageType.SUBMIT:
                        submit(c, f.payload);
                        break;
                    case MessageType.HISTORY_REQ:
                        history(c, f.payload);
                        break;
                    case MessageType.CLIENT_HELLO:
                        hello(c, f.payload);
                        break;
                    case MessageType.SUBSCRIBE:
                        subscribe(c, f.payload);
                        break;
                    case MessageType.CATALOG_REQ:
                        catalog(c, f.payload);
                        break;
                    case MessageType.ENROLL:
                        if (node.altas() != null) node.altas().enroll(c, f.payload);
                        else sinIa(c, f.payload);
                        break;
                    case MessageType.MODEL_ACTIVATE:
                        if (node.activaciones() != null) node.activaciones().modelActivate(c, f.payload);
                        else sinIa(c, f.payload);
                        break;
                    default:
                        // Tipos desconocidos, de otros rangos o en dirección nodo→cliente: se ignoran.
                        break;
                }
            }
        } catch (IOException e) {
            // conexión cerrada o trama inválida: se cierra solo esta conexión
        } finally {
            node.applier.desuscribir(c);
            c.close();
        }
    }

    // ------------------------------------------------------------------ SUBMIT

    private void submit(Conn c, byte[] payload) {
        long reqId;
        byte[] entry;
        try {
            In in = new In(payload);
            reqId = in.u64();
            entry = in.bytes();
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, 0, Applier.errorText(1)));
            return;
        }
        if (entry.length < 1 || entry.length > MAX_ENTRY) {
            c.send(MessageType.ERROR, Node.error(1, reqId, "la entrada debe medir de 1 a 1000000 bytes"));
            return;
        }
        Sobre s = Sobre.decodificar(entry);
        if (s == null) {
            c.send(MessageType.ERROR, Node.error(1, reqId, "sobre mal formado"));
            return;
        }
        if (!MensajesCliente.permitidaAClientes(s)) {
            c.send(MessageType.ERROR, Node.error(12, reqId, Applier.errorText(12)));
            return;
        }
        // Siempre se propone y se responde al aplicar: un duplicado devuelve la respuesta de la original. La espera
        // se registra antes de proponer, así no hay carrera con la aplicación.
        Applier.Waiter w = node.applier.await(s.origen(), s.seq(), c, reqId);
        CompletableFuture<Long> f;
        try {
            f = node.engine().propose(entry);
        } catch (RuntimeException ex) {
            f = CompletableFuture.failedFuture(ex);
        }
        f.whenComplete((idx, err) -> {
            if (err == null) return;
            Throwable cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
            if (!node.applier.cancel(s.origen(), s.seq(), w)) return;
            if (cause instanceof NotLeaderException nle) {
                redirect(c, reqId, nle.leaderHint);
            } else {
                // Cualquier otra falla del motor se informa como «sin quórum»; el cliente reintenta.
                c.send(MessageType.ERROR, Node.error(5, reqId, "sin quórum: " + cause.getMessage()));
            }
        });
    }

    private void redirect(Conn c, long reqId, int leader) {
        ClusterConfig.NodeAddress a = leader == 0 || leader == node.self ? null : node.cfg.node(leader);
        if (a == null) {
            c.send(MessageType.ERROR, Node.error(5, reqId, Applier.errorText(5)));
        } else {
            c.send(MessageType.REDIRECT, new WireWriter().u8(a.id).str(a.host).u16(a.clientPort).toBytes());
        }
    }

    // ------------------------------------------------------------------ CLIENT_HELLO, SUBSCRIBE, CATALOG_REQ

    private void hello(Conn c, byte[] payload) {
        long reqId;
        try {
            In in = new In(payload);
            reqId = in.u64();
            in.str();
            in.u8();
            in.end();
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, 0, Applier.errorText(1)));
            return;
        }
        int lider = node.engine().state().leaderId;
        c.send(MessageType.CLIENT_WELCOME,
                MensajesCliente.welcome(reqId, node.self, lider, node.sm.lastIndex(), node.cfg.nodes));
    }

    private void subscribe(Conn c, byte[] payload) {
        long reqId, desde;
        try {
            In in = new In(payload);
            reqId = in.u64();
            desde = in.u64();
            in.end();
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, 0, Applier.errorText(1)));
            return;
        }
        // SUBSCRIBE_OK va antes que los EVENT de recuperación: se arma con el índice que la suscripción va a usar,
        // tomando el monitor para que nada se aplique en medio.
        synchronized (node.sm) {
            long ultimo = node.sm.lastIndex();
            if (Long.compareUnsigned(desde, ultimo) < 0 && ultimo - desde > Applier.MAX_BRECHA) {
                c.send(MessageType.ERROR, Node.error(13, reqId, Applier.errorText(13)));
                return;
            }
            c.send(MessageType.SUBSCRIBE_OK, MensajesCliente.subscribeOk(reqId, ultimo));
            node.applier.suscribir(c, desde);
        }
    }

    private void catalog(Conn c, byte[] payload) {
        long reqId;
        try {
            In in = new In(payload);
            reqId = in.u64();
            in.end();
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, 0, Applier.errorText(1)));
            return;
        }
        c.send(MessageType.CATALOG, MensajesCliente.catalog(reqId, node.sm.catalogo()));
    }

    private void sinIa(Conn c, byte[] payload) {
        long reqId = 0;
        try {
            reqId = new In(payload).u64();
        } catch (In.Malformed m) {
            // sin reqId legible
        }
        c.send(MessageType.ERROR, Node.error(23, reqId, Applier.errorText(23)));
    }

    // ------------------------------------------------------------------ HISTORY_REQ

    private void history(Conn c, byte[] payload) {
        long reqId, after, limit;
        try {
            In in = new In(payload);
            reqId = in.u64();
            after = in.u64();
            limit = in.u32();
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, 0, Applier.errorText(1)));
            return;
        }
        StateMachine sm = node.sm;
        WireWriter items = new WireWriter();
        int n = 0;
        long size = 8 + 1 + 4;
        boolean more;
        synchronized (sm) {
            long last = sm.lastIndex();
            long i = after;
            // Con límite 0 no va ninguna entrada (hayMás indica si quedan).
            while (Long.compareUnsigned(i, last) < 0 && n < limit) {
                byte[] v = sm.clientView(i + 1);
                long add = 8 + 4 + v.length;
                if (n > 0 && size + add > MAX_PAYLOAD) break;
                items.u64(i + 1).bytes(v);
                size += add;
                n++;
                i++;
            }
            more = Long.compareUnsigned(i, last) < 0;
        }
        byte[] body = items.toBytes();
        c.send(MessageType.HISTORY_RESP, new WireWriter().u64(reqId).u8(more ? 1 : 0).u32(n).raw(body).toBytes());
    }
}
