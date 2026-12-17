package mainserver.pasarela;

import mainserver.config.ClusterConfig;
import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import mainserver.wire.MessageType;
import mainserver.wire.WireReader;
import mainserver.wire.WireWriter;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Catálogo leído de los nodos: {@code CATALOG_REQ} al puerto de clientes (interfaces.md §2, §2.3) de los nodos del
 * archivo de configuración, con conmutación: empieza por el último que respondió y, si no responde, prueba el
 * siguiente. Plazos de la pasarela: {@code client.connect.timeout} para conectar y {@code client.request.timeout}
 * para recibir {@code CATALOG}. Una conexión nueva por consulta.
 *
 * <p><b>Hilos:</b> ninguno propio; corre en el hilo que consulta (lo serializa {@link CatalogoCamaras}).
 * <b>Candados:</b> ninguno; {@code preferido}, {@code actual} y {@code cerrado} son {@code volatile}.
 * {@link #close()} cierra la consulta en curso para no colgar el cierre de la pasarela.
 */
final class CatalogoNodos implements FuenteCatalogo, AutoCloseable {
    private final List<ClusterConfig.NodeAddress> nodos;
    private final int conexionMs;
    private final int peticionMs;
    private final AtomicLong reqIds = new AtomicLong();
    private volatile int preferido;
    private volatile Socket actual;
    private volatile boolean cerrado;

    CatalogoNodos(ClusterConfig config) {
        this.nodos = config.nodes;
        this.conexionMs = Math.max(1, config.connectTimeoutMs);
        this.peticionMs = Math.max(1, config.requestTimeoutMs);
    }

    @Override
    public Map<Integer, String> camaras() throws IOException {
        int n = nodos.size();
        int inicio = preferido;
        String ultimo = "sin nodos";
        for (int k = 0; k < n; k++) {
            if (cerrado) throw new IOException("pasarela detenida");
            int i = (inicio + k) % n;
            ClusterConfig.NodeAddress nodo = nodos.get(i);
            try {
                Map<Integer, String> m = pedir(nodo);
                preferido = i;
                return m;
            } catch (IOException e) {
                ultimo = "nodo " + nodo.id + ": " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        }
        throw new IOException("ningún nodo respondió el catálogo (" + ultimo + ")");
    }

    private Map<Integer, String> pedir(ClusterConfig.NodeAddress nodo) throws IOException {
        long reqId = reqIds.incrementAndGet();
        try (Socket s = new Socket()) {
            actual = s;
            if (cerrado) throw new IOException("pasarela detenida");
            s.connect(new InetSocketAddress(nodo.host, nodo.clientPort), conexionMs);
            s.setTcpNoDelay(true);
            long fin = System.nanoTime() + peticionMs * 1_000_000L;
            s.setSoTimeout(peticionMs);
            FrameCodec c = new FrameCodec(new BufferedInputStream(s.getInputStream()),
                    new BufferedOutputStream(s.getOutputStream()));
            c.write(MessageType.CATALOG_REQ, peticion(reqId));
            while (true) {
                long resto = (fin - System.nanoTime()) / 1_000_000L;
                if (resto <= 0) throw new SocketTimeoutException("CATALOG no llegó a tiempo");
                s.setSoTimeout((int) Math.min(resto, Integer.MAX_VALUE));
                Frame f = c.read();
                if (f.type == MessageType.CATALOG) {
                    Map<Integer, String> m = decodificar(f.payload, reqId);
                    if (m != null) return m;
                } else if (f.type == MessageType.ERROR) {
                    WireReader r = new WireReader(f.payload);
                    int codigo = r.u16();
                    long id = r.u64();
                    String msg = r.str();
                    if (id == reqId || id == 0) throw new IOException("ERROR " + codigo + ": " + msg);
                }
                // otros tipos: se ignoran (interfaces.md §1)
            }
        } finally {
            actual = null;
        }
    }

    /** Carga de {@code CATALOG_REQ}: {@code u64 reqId}. */
    static byte[] peticion(long reqId) {
        return new WireWriter().u64(reqId).toBytes();
    }

    /**
     * Cámaras de una carga de {@code CATALOG} (interfaces.md §2): {@code u64 reqId}, {@code u64 índice},
     * {@code u32 versiónEmbeddings}, {@code u32 versiónDetector}, personas y cámaras. {@code null} si el
     * {@code reqId} no es el esperado; {@link IOException} si la carga está truncada o le sobran bytes.
     */
    static Map<Integer, String> decodificar(byte[] carga, long reqId) throws IOException {
        WireReader r = new WireReader(carga);
        if (r.u64() != reqId) return null;
        r.u64();
        r.u32();
        r.u32();
        int personas = r.u16();
        for (int i = 0; i < personas; i++) {
            r.u32();
            r.str();
        }
        int nc = r.u16();
        Map<Integer, String> m = new LinkedHashMap<>();
        for (int i = 0; i < nc; i++) {
            int id = r.u16();
            r.str();
            m.put(id, r.str());
        }
        if (r.remaining() != 0) throw new IOException("CATALOG con bytes sobrantes");
        return m;
    }

    @Override
    public void close() {
        cerrado = true;
        Socket s = actual;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignorada) {
                // ya cerrado
            }
        }
    }
}
