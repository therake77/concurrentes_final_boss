package mainserver.nodo;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import mainserver.ia.ControladorFalso;
import mainserver.node.Hashes;
import mainserver.node.Hex;
import mainserver.node.MaquinaEstados;
import mainserver.nodo.ClusterSmoke.Node;
import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import mainserver.wire.MessageType;
import mainserver.wire.Sobre;
import mainserver.wire.WireReader;
import mainserver.wire.WireWriter;

/**
 * Humo de punta a punta del pipeline en una PC: 4 procesos {@code Main}, un {@link ControladorFalso} (embeddings =
 * vector base según el primer píxel del recorte), una cámara MJPEG falsa y el detector real ({@code DETECTOR_LIB})
 * con el modelo "cuadrado" de {@code DetectorTests} puesto en {@code detector.modelos}.
 *
 * <ol>
 *   <li>{@code MODEL_ACTIVATE} del detector y de los embeddings.</li>
 *   <li>{@code ENROLL} de "Ana" con 3 fotos subidas al almacén.</li>
 *   <li>{@code CAMERA_ADD} de la cámara 1: su dueña (instancia 1, D-12) propone un {@code DETECTION} de Ana, uno
 *       solo mientras siga a la vista (D-15).</li>
 *   <li>Se mata la instancia 1: alguien propone {@code INSTANCE_DOWN(1)}, la cámara pasa a la 2 y esta registra a
 *       Ana otra vez.</li>
 * </ol>
 *
 * <pre>DETECTOR_LIB=... ./build.sh run mainserver.nodo.PipelineSmoke [vr|tendermint|narwhal|hotstuff]</pre>
 */
public final class PipelineSmoke {
    private PipelineSmoke() {}

    public static void main(String[] args) throws Exception {
        String alg = args.length > 0 ? args[0] : "vr";
        String lib = System.getenv("DETECTOR_LIB");
        if (lib == null || lib.isBlank()) {
            System.out.println("falta DETECTOR_LIB");
            System.exit(2);
        }
        Path dir = Files.createTempDirectory("mainserver-pipeline-" + alg);
        String run = "pipe" + System.currentTimeMillis() % 100000;
        byte[] detector = modeloCuadrado();
        byte[] shaDet = Hashes.sha256(detector);
        Path modelos = Files.createDirectories(dir.resolve("modelos"));
        Files.write(modelos.resolve(Hex.of(shaDet) + ".cubw"), detector);
        byte[] emb = "embeddings-falso".getBytes(StandardCharsets.US_ASCII);
        byte[] shaEmb = Hashes.sha256(emb);

        ControladorFalso ia = new ControladorFalso("A");
        ia.modelos.put(Hex.of(shaEmb), emb); // como tras «aicontroller importar»: MODEL_ACTIVATE lo comprueba
        Camara cam = new Camara(jpeg(160, 120, 40, 40));
        List<Node> nodes = new ArrayList<>();
        StringBuilder props = new StringBuilder();
        for (int i = 1; i <= 4; i++) {
            Node n = new Node(i, ClusterSmoke.freePort(), ClusterSmoke.freePort(), ClusterSmoke.freePort());
            nodes.add(n);
            props.append("node.").append(i).append("=127.0.0.1:").append(n.clientPort).append(':')
                    .append(n.consensusPort).append(':').append(n.filesPort).append('\n');
        }
        props.append("client.connect.timeout=1000\nclient.request.timeout=3000\n");
        props.append("vr.heartbeat=50\nvr.viewchange.timeout=400\n");
        props.append("ai.controller.1=").append(ia.direccion()).append('\n');
        props.append("detector.lib=").append(lib.replace("\\", "/")).append('\n');
        props.append("detector.modelos=").append(modelos.toString().replace("\\", "/")).append('\n');
        props.append("detector.umbral=0.99\ncamaras.fps=5\ninstancias.timeout.ms=3000\ninstancias.gracia.ms=8000\n");
        props.append("metricas.ms=1000\n");
        Path cfg = dir.resolve("cluster.properties");
        Files.writeString(cfg, props.toString());
        System.out.println("pipeline " + alg + " en " + dir);

        boolean ok = false;
        Eventos ev = null;
        try {
            for (Node n : nodes) ClusterSmoke.launch(n, alg, run, cfg, dir);
            ClusterSmoke.waitUntil(() -> ClusterSmoke.countActive(nodes) == 4, 20000, "los 4 nodos activos");
            ev = new Eventos(nodes.get(3).clientPort);
            System.out.println("1) nodos activos");

            long[] r = pedir(nodes.get(2).clientPort, MessageType.MODEL_ACTIVATE,
                    new WireWriter().u64(1).u8(MaquinaEstados.MODELO_DETECTOR).bytes(shaDet).toBytes(),
                    MessageType.MODEL_ACTIVATE_OK);
            System.out.println("   detector activo: índice " + r[0] + ", versión " + r[1]);
            r = pedir(nodes.get(1).clientPort, MessageType.MODEL_ACTIVATE,
                    new WireWriter().u64(2).u8(MaquinaEstados.MODELO_EMBEDDINGS).bytes(shaEmb).toBytes(),
                    MessageType.MODEL_ACTIVATE_OK);
            System.out.println("   embeddings activos: índice " + r[0] + ", versión " + r[1]);

            WireWriter alta = new WireWriter().u64(3).str("cli-pipeline").u64(1).str("Ana").u16(3);
            for (int i = 0; i < 3; i++) {
                byte[] foto = jpeg(120, 120, 20 + 10 * i, 30);
                byte[] id = Hashes.sha256(foto);
                ClusterSmoke.putBlob(nodes.get(i).filesPort, id, foto);
                alta.bytes(id);
            }
            r = pedir(nodes.get(3).clientPort, MessageType.ENROLL, alta.toBytes(), MessageType.ENROLL_OK);
            System.out.println("2) ENROLL de Ana: índice " + r[0] + ", personaId " + r[1]);
            if (r[1] != 1) throw new AssertionError("personaId " + r[1]);

            new ClusterSmoke.Proponente(nodes, "admin-pipeline").proponer(MaquinaEstados.CAMERA_ADD,
                    new WireWriter().u16(1).str(cam.url()).str("Puerta").toBytes());
            Eventos e = ev;
            ClusterSmoke.waitUntil(() -> e.detecciones().size() >= 1, 20000, "DETECTION de la cámara 1");
            String primero = e.detecciones().get(0);
            System.out.println("3) DETECTION de " + primero);
            if (!primero.startsWith("ms1-")) throw new AssertionError("la cámara 1 es de la instancia 1 (D-12)");
            Thread.sleep(4000);
            if (e.detecciones().size() != 1) {
                throw new AssertionError("con Ana a la vista hubo " + e.detecciones().size() + " DETECTION (D-15)");
            }
            System.out.println("   una sola DETECTION en 4 s con Ana a la vista");

            nodes.get(0).proc.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            System.out.println("4) maté a la instancia 1");
            ClusterSmoke.waitUntil(() -> e.bajas.contains(1), 30000, "INSTANCE_DOWN(1)");
            ClusterSmoke.waitUntil(() -> e.detecciones().size() >= 2, 30000, "DETECTION de la instancia 2");
            String segundo = e.detecciones().get(1);
            System.out.println("   INSTANCE_DOWN(1) y DETECTION de " + segundo);
            if (!segundo.startsWith("ms2-")) throw new AssertionError("la cámara 1 pasa a la instancia 2 (D-12)");
            ok = true;
        } catch (Throwable t) {
            System.out.println("FALLA: " + t);
            System.out.println("   registros en " + dir);
        } finally {
            if (ev != null) ev.cerrar();
            for (Node n : nodes) if (n.proc != null) n.proc.destroyForcibly();
            cam.close();
            ia.close();
        }
        System.out.println(ok ? "OK pipeline " + alg : "FALLA pipeline " + alg);
        System.exit(ok ? 0 : 1);
    }

    static byte[] modeloCuadrado() throws Exception {
        java.lang.reflect.Method m = Class.forName("mainserver.detector.DetectorTests").getDeclaredMethod("modeloCuadrado");
        m.setAccessible(true);
        return (byte[]) m.invoke(null);
    }

    /** JPEG negro con un cuadrado blanco de 8×8 (la "cara" del modelo cuadrado), con calidad alta. */
    static byte[] jpeg(int w, int h, int x, int y) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, w, h);
        g.setColor(Color.WHITE);
        g.fillRect(x, y, 8, 8);
        g.dispose();
        ImageWriter wr = ImageIO.getImageWritersByFormatName("jpg").next();
        ImageWriteParam p = wr.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(1f);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (var out = ImageIO.createImageOutputStream(b)) {
            wr.setOutput(out);
            wr.write(null, new IIOImage(img, null, null), p);
        }
        wr.dispose();
        return b.toByteArray();
    }

    /** Envía una petición y espera la respuesta (salta EVENT); devuelve los dos números que siguen al reqId. */
    static long[] pedir(int puerto, int tipo, byte[] carga, int esperado) throws Exception {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", puerto), 1000);
            s.setSoTimeout(90_000);
            FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
            c.write(tipo, carga);
            while (true) {
                Frame f = c.read();
                WireReader r = new WireReader(f.payload);
                if (f.type == esperado) {
                    r.u64();
                    long a = r.u64();
                    long b = r.u32();
                    return new long[] {a, b};
                }
                if (f.type == MessageType.ERROR) {
                    int codigo = r.u16();
                    r.u64();
                    throw new IOException("ERROR " + codigo + ": " + r.str());
                }
            }
        }
    }

    /** Suscriptor que guarda el origen de cada DETECTION y las instancias dadas de baja. */
    static final class Eventos {
        private final Socket socket = new Socket();
        private final List<String> detecciones = new CopyOnWriteArrayList<>();
        final List<Integer> bajas = new CopyOnWriteArrayList<>();

        Eventos(int puerto) throws IOException {
            socket.connect(new InetSocketAddress("127.0.0.1", puerto), 1000);
            FrameCodec c = new FrameCodec(socket.getInputStream(), socket.getOutputStream());
            c.write(MessageType.SUBSCRIBE, new WireWriter().u64(1).u64(0).toBytes());
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        Frame f = c.read();
                        if (f.type != MessageType.EVENT) continue;
                        WireReader r = new WireReader(f.payload);
                        r.u64();
                        Sobre s = Sobre.decodificar(r.bytes());
                        if (s.tipo() == MaquinaEstados.DETECTION) detecciones.add(s.origen());
                        if (s.tipo() == MaquinaEstados.INSTANCE_DOWN) bajas.add(s.cuerpo()[0] & 0xFF);
                    }
                } catch (Exception e) {
                    // cerrado
                }
            }, "eventos");
            t.setDaemon(true);
            t.start();
        }

        List<String> detecciones() {
            return detecciones;
        }

        void cerrar() throws IOException {
            socket.close();
        }
    }

    /** Cámara MJPEG mínima que repite un JPEG a ~10 fps. Hilos: uno que acepta y uno por conexión (daemon). */
    static final class Camara implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final byte[] jpeg;

        Camara(byte[] jpeg) throws IOException {
            this.jpeg = jpeg;
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket s = server.accept();
                        Thread h = new Thread(() -> servir(s), "camara-conexion");
                        h.setDaemon(true);
                        h.start();
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "camara-aceptar");
            t.setDaemon(true);
            t.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort() + "/video";
        }

        private void servir(Socket s) {
            try (s; InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream()) {
                byte[] buf = new byte[4096];
                StringBuilder pedido = new StringBuilder();
                while (!pedido.toString().contains("\r\n\r\n")) {
                    int n = in.read(buf);
                    if (n < 0) return;
                    pedido.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                }
                out.write(("HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frontera\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                while (true) {
                    out.write(("--frontera\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpeg.length + "\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    out.write(jpeg);
                    out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    Thread.sleep(100);
                }
            } catch (IOException | InterruptedException e) {
                // el nodo cerró
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
