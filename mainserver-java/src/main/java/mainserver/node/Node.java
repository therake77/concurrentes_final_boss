package mainserver.node;

import mainserver.config.ClusterConfig;
import mainserver.consensus.ConsensusEngine;
import mainserver.consensus.EngineContext;
import mainserver.consensus.EngineState;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import mainserver.camaras.ParametrosCamaras;
import mainserver.ia.ClienteIA;
import mainserver.reconocimiento.ModelosDetector;
import mainserver.reconocimiento.Reconocimiento;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

/**
 * Un nodo en marcha: une la máquina de estados, el aplicador, los 3 puertos y el motor de consenso; y, después de
 * reconstruir el estado, el cliente de los {@code AIController}, el módulo de cámaras con su pipeline, los latidos
 * entre instancias, el alta y la activación de modelos.
 */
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
    private Proponedor proponedor;
    private ClienteIA ia;
    private CamarasNodo camaras;
    private Latidos latidos;
    private Altas altas;
    private Activaciones activaciones;
    /** Si es {@code false} no se arrancan cámaras, IA ni latidos (pruebas del núcleo y {@code ClusterSmoke}). */
    private boolean conModulos = true;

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
        if (conModulos) iniciarModulos();
    }

    void sinModulos() {
        conModulos = false;
    }

    /**
     * Cámaras, IA, latidos, alta y activación de modelos, con las claves de la configuración (ver
     * {@code ejemplo.properties}). Se llama con el estado ya reconstruido.
     */
    private void iniciarModulos() throws IOException {
        long arranque = System.currentTimeMillis();
        proponedor = new Proponedor(this, arranque, cfg.getLong("proponer.reintento.ms", 3000),
                cfg.getLong("proponer.plazo.ms", 30_000));
        List<String> controllers = new ArrayList<>(cfg.withPrefix("ai.controller.").values());
        if (!controllers.isEmpty()) {
            ia = new ClienteIA(controllers, self, run, ClienteIA.Plazos.porDefecto());
            ia.iniciar();
        } else {
            log("ia: no hay controllers configurados (ai.controller.*): sin embeddings ni altas");
        }
        String extra = cfg.getString("detector.modelos", "");
        ArchivosModelos archivos = new ArchivosModelos(dataDir.resolve(run).resolve("modelos-" + self),
                extra.isBlank() ? null : Paths.get(extra), ia);
        float umbralDetector = (float) real("detector.umbral", 0.86);
        ModelosDetector modelos = new ModelosDetector(cfg.getString("detector.lib", ""), Reconocimiento.MAX_CAJAS,
                sha -> archivos.obtener(MaquinaEstados.MODELO_DETECTOR, sha));
        long plazoEmbed = cfg.getLong("reconocimiento.embed.ms", 1500);
        Reconocimiento.Parametros rp = new Reconocimiento.Parametros(self, umbralDetector,
                (float) real("reconocimiento.umbral", 0.5), cfg.getLong("reconocimiento.filtro.ms", 15_000),
                Boolean.parseBoolean(cfg.getString("reconocimiento.sinFiltro", "false")), plazoEmbed);
        if (rp.sinFiltro()) log("camaras: MODO DE PRUEBA SIN FILTRO (D-15): cada rostro de cada frame es una DETECTION");
        Reconocimiento.Servicios servicios = new Reconocimiento.Servicios() {
            @Override
            public CompletableFuture<float[][]> embed(byte[] sha, List<byte[]> recortes) {
                return ia == null ? CompletableFuture.failedFuture(new ClienteIA.SinIA("sin controllers"))
                        : ia.embed(sha, recortes, plazoEmbed);
            }

            @Override
            public CompletableFuture<byte[]> guardarFrame(byte[] jpeg) {
                byte[] j = CamarasNodo.ajustarJpeg(jpeg, FileServer.MAX_CHUNK);
                return j == null ? CompletableFuture.failedFuture(new IOException("frame de " + jpeg.length
                        + " bytes: no entra en un blob")) : files.guardar(j);
            }

            @Override
            public CompletableFuture<Integer> proponerDeteccion(byte[] cuerpo) {
                return proponedor.proponer(MaquinaEstados.DETECTION, cuerpo).thenApply(Proponedor.Aplicada::resultado);
            }
        };
        ParametrosCamaras pd = ParametrosCamaras.porDefecto();
        ParametrosCamaras pc = new ParametrosCamaras(real("camaras.fps", pd.fpsMuestreo()), pd.capacidadCola(),
                pd.timeoutConexionMs(), pd.timeoutLecturaMs(), pd.esperaMinMs(), pd.esperaMaxMs(), pd.plazoLectorMs(),
                pd.plazoProcesoMs(), pd.intervaloVigilanteMs(), pd.fallosFueraDeLinea(), pd.maxBytesFrame());
        camaras = new CamarasNodo(this, pc, rp, servicios, modelos, cfg.getLong("camaras.reasignar.ms", 500),
                cfg.getLong("metricas.ms", 5000));
        camaras.iniciar();
        latidos = new Latidos(this, proponedor, cfg.getLong("instancias.timeout.ms", 4000),
                cfg.getLong("instancias.gracia.ms", 20_000), camaras::sano, camaras::motivoFalla);
        latidos.iniciar();
        altas = new Altas(this, ia, modelos, umbralDetector);
        activaciones = new Activaciones(this, ia, archivos, sm.lastIndex());
        activaciones.iniciar();
    }

    private double real(String clave, double porDefecto) throws IOException {
        String v = cfg.getString(clave, null);
        if (v == null) return porDefecto;
        try {
            return Double.parseDouble(v.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw new IOException(clave + ": se esperaba un número y es «" + v + "»");
        }
    }

    public Proponedor proponedor() {
        return proponedor;
    }

    Altas altas() {
        return altas;
    }

    Activaciones activaciones() {
        return activaciones;
    }

    CamarasNodo camaras() {
        return camaras;
    }

    ClienteIA ia() {
        return ia;
    }

    Latidos latidos() {
        return latidos;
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
