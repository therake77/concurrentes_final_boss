package mainserver.node;

import mainserver.config.ClusterConfig;
import mainserver.consensus.ConsensusEngine;
import mainserver.consensus.EngineContext;
import mainserver.consensus.EngineState;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

/** Un nodo en marcha: une la máquina de estados, el aplicador, los 3 puertos y el motor de consenso. */
public final class Node {
    public final int self;
    public final int algorithm;
    public final String algorithmName;
    public final String run;
    public final ClusterConfig cfg;
    public final int[] ids;
    public final MaquinaEstados sm;
    public final Counters counters = new Counters();
    public final Applier applier;
    private final Wal wal;
    private ConsensusEngine engine;
    private PeerNetwork peers;
    private ClientServer clients;
    private FileServer files;
    private ServerSocket clientSocket, consensusSocket, filesSocket;
    final java.nio.file.Path dataDir;

    public Node(int self, int algorithm, String algorithmName, String run, ClusterConfig cfg, Wal wal,
            java.nio.file.Path dataDir) {
        this.self = self;
        this.algorithm = algorithm;
        this.algorithmName = algorithmName;
        this.run = run;
        this.cfg = cfg;
        this.wal = wal;
        this.dataDir = dataDir;
        this.ids = cfg.nodes.stream().mapToInt(n -> n.id).sorted().toArray();
        this.sm = new MaquinaEstados(cfg.nodes.size());
        this.applier = new Applier(this);
    }

    public static void log(String msg) {
        System.err.println("[" + java.time.LocalTime.now() + "] " + msg);
    }

    /** Escucha en los 3 puertos; si alguno no se puede abrir, aborta (protocolo-cable.md §8, último párrafo). */
    void bind() {
        ClusterConfig.NodeAddress me = cfg.node(self);
        clientSocket = listen(me.host, me.clientPort, "clientes");
        consensusSocket = listen(me.host, me.consensusPort, "consenso");
        filesSocket = listen(me.host, me.filesPort, "archivos");
        Main.onAbort(this::closeSockets);
    }

    private ServerSocket listen(String host, int port, String what) {
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(InetAddress.getByName(host), port), 128);
            return s;
        } catch (IOException e) {
            Main.abort("no se puede escuchar en el puerto de " + what + " " + host + ":" + port + ": " + e.getMessage());
            return null;
        }
    }

    private void closeSockets() {
        for (ServerSocket s : new ServerSocket[] {clientSocket, consensusSocket, filesSocket}) {
            try {
                if (s != null) s.close();
            } catch (IOException ignored) {
                // abortando
            }
        }
    }

    /** Arranca: relee el WAL con el motor, reaplica, abre los puertos a los clientes y saluda a los pares. */
    void start(String engineClass) throws Exception {
        peers = new PeerNetwork(this, consensusSocket);
        EngineContext ctx = new EngineContext(self, ids, cfg, wal, peers, Node::log);
        engine = (ConsensusEngine) Class.forName(engineClass).getConstructor(EngineContext.class).newInstance(ctx);
        applier.start();
        engine.start(applier);
        applier.awaitApplied();
        log("nodo " + self + " (" + algorithmName + ", corrida " + run + "): estado reconstruido hasta el índice "
                + sm.lastIndex());
        files = new FileServer(this, filesSocket);
        files.start();
        clients = new ClientServer(this, clientSocket);
        clients.start();
        peers.start();
    }

    /** Lo llama la red de pares al pasar a activo. */
    void activate() {
        log("nodo " + self + ": activo");
        engine.activate();
    }

    public ConsensusEngine engine() {
        return engine;
    }

    public PeerNetwork peers() {
        return peers;
    }

    public FileServer files() {
        return files;
    }

    public boolean active() {
        return peers != null && peers.isActive();
    }

    /** Carga de {@code STATE_RESP} (protocolo-cable.md §3.3). */
    public byte[] stateResp() {
        EngineState st = engine.state();
        Object[] p = sm.progress();
        WireWriter w = new WireWriter()
                .u8(self).str("java").u8(algorithm).str(run).u8(active() ? 1 : 0)
                .u8(st.role.code).u64(st.term).u32(st.round).u8(st.leaderId)
                .u64((Long) p[0]).u64(Math.max(st.lastIndex, (Long) p[0])).bytes((byte[]) p[1]);
        counters.write(w);
        return w.toBytes();
    }

    /** Responde las tramas generales de cualquier puerto. Devuelve {@code true} si la trama era general. */
    boolean handleGeneral(Conn c, mainserver.wire.Frame f) {
        if (f.type == MessageType.PING) {
            c.send(MessageType.PONG, f.payload);
            return true;
        }
        if (f.type == MessageType.STATE_REQ) {
            c.send(MessageType.STATE_RESP, stateResp());
            return true;
        }
        return f.type >= 0x01 && f.type <= 0x0F;
    }

    static byte[] error(int code, long reqId, String msg) {
        return new WireWriter().u16(code).u64(reqId).str(msg).toBytes();
    }
}
