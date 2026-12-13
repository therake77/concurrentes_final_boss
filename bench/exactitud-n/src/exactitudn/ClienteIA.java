package exactitudn;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pide embeddings a uno o dos {@code AIController} por la interfaz de {@code interfaces.md} §3, como lo
 * haría un {@code MainServer}: una conexión por controller, {@code AI_HELLO}, reparto de peticiones y
 * reintento en el otro ante plazo vencido, {@code ERROR} o conexión caída. {@code VERSION_NOT_LOADED} se
 * reintenta a los 500 ms en el mismo controller. {@code BUSY}: un MainServer descartaría el frame; aquí no
 * se puede perder ninguna foto, así que se espera y se reintenta (alternando de controller).
 *
 * <p>Hilos que crea:
 * <ul>
 *   <li>{@code pedidor-N} (los de {@link #embedTodo}, "en vuelo"): cada uno envía un lote y espera su
 *       respuesta.</li>
 *   <li>{@code lector-host:puerto}, uno por conexión abierta: lee tramas y completa la petición por
 *       {@code reqId}.</li>
 *   <li>{@code vigilante}: cierra una conexión si una escritura se queda bloqueada más del plazo.</li>
 * </ul>
 * Candados y estructuras compartidas:
 * <ul>
 *   <li>{@code Controlador.candado}: protege la conexión vigente de ese controller (abrir y reemplazar) y
 *       la hora antes de la cual no se reintenta conectar.</li>
 *   <li>{@code Conexion.candadoEscritura}: impide que dos hilos mezclen bytes en el socket de salida.</li>
 *   <li>{@code Conexion.pendientes} (mapa concurrente) y {@code Conexion.rota} (volatile): peticiones en
 *       vuelo; los usan el pedidor y el lector.</li>
 * </ul>
 */
public final class ClienteIA implements AutoCloseable {

    /** Parámetros de la conexión. Los plazos en milisegundos. */
    public static final class Opciones {
        /** No es un MainServer: 0 para no chocar con las instancias 1..N. */
        public int idInstancia = 0;
        public String corrida = "exactitud-n";
        /** Plazo de EMBED (D-35: 1 s). */
        public int plazoMs = 1000;
        public int conexionMs = 2000;
        public int reintentoModeloMs = 500;
        /** Cuánto insistir ante VERSION_NOT_LOADED antes de rendirse. */
        public int esperaModeloMs = 60_000;
        /** Cuánto insistir ante BUSY antes de rendirse. */
        public int esperaOcupadoMs = 60_000;
        /** Fallos (plazo, ERROR, conexión) tolerados por lote, sumando los dos controllers. */
        public int maxFallos = 6;
        public int pausaFalloMs = 200;
    }

    /** Cuántas veces ocurrió cada cosa; se informa al terminar y lo comprueban las pruebas. */
    public static final class Contadores {
        public final AtomicLong lotes = new AtomicLong();
        public final AtomicLong sinModelo = new AtomicLong();
        public final AtomicLong ocupado = new AtomicLong();
        public final AtomicLong fallos = new AtomicLong();

        @Override
        public String toString() {
            return "lotes=" + lotes + " VERSION_NOT_LOADED=" + sinModelo + " BUSY=" + ocupado + " fallos=" + fallos;
        }
    }

    public final Contadores contadores = new Contadores();
    private final Opciones op;
    private final List<Controlador> controladores = new ArrayList<>();
    private final AtomicLong siguienteReqId = new AtomicLong(1);
    private final AtomicInteger turno = new AtomicInteger();
    private final ScheduledThreadPoolExecutor vigilante;

    /** @param direcciones una o dos direcciones {@code host:puerto} */
    public ClienteIA(List<String> direcciones, Opciones op) {
        if (direcciones.isEmpty()) throw new IllegalArgumentException("falta al menos un controller");
        this.op = op;
        for (String d : direcciones) {
            int i = d.lastIndexOf(':');
            if (i <= 0) throw new IllegalArgumentException("controller debe ser host:puerto: " + d);
            controladores.add(new Controlador(d.substring(0, i), Integer.parseInt(d.substring(i + 1))));
        }
        vigilante = new ScheduledThreadPoolExecutor(1, fabrica("vigilante"));
        vigilante.setRemoveOnCancelPolicy(true);
    }

    private static ThreadFactory fabrica(String nombre) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, nombre + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /**
     * Embeddings de todos los recortes, en el mismo orden.
     *
     * @param lote recortes por EMBED (1 a 64)
     * @param enVuelo lotes pedidos a la vez
     */
    public float[][] embedTodo(byte[] modelo, List<byte[]> recortes, int lote, int enVuelo)
            throws IOException, InterruptedException {
        if (lote < 1 || lote > Cable.LOTE_MAX) throw new IllegalArgumentException("lote de 1 a 64: " + lote);
        float[][] salida = new float[recortes.size()][];
        ExecutorService pedidores = Executors.newFixedThreadPool(Math.max(1, enVuelo), fabrica("pedidor"));
        try {
            ExecutorCompletionService<Void> servicio = new ExecutorCompletionService<>(pedidores);
            int tareas = 0;
            for (int desde = 0; desde < recortes.size(); desde += lote) {
                int inicio = desde;
                List<byte[]> parte = recortes.subList(desde, Math.min(desde + lote, recortes.size()));
                Callable<Void> tarea = () -> {
                    // Cada tarea escribe solo su tramo de 'salida'; Future.get() publica la escritura.
                    float[][] v = embed(modelo, parte);
                    System.arraycopy(v, 0, salida, inicio, v.length);
                    return null;
                };
                servicio.submit(tarea);
                tareas++;
            }
            // En orden de terminación: el primer lote que falle corta todo.
            for (int i = 0; i < tareas; i++) {
                try {
                    servicio.take().get();
                } catch (ExecutionException e) {
                    Throwable c = e.getCause();
                    if (c instanceof IOException io) throw io;
                    throw new IOException("fallo pidiendo embeddings: " + c, c);
                }
            }
        } finally {
            pedidores.shutdownNow();
        }
        return salida;
    }

    /** Un lote de 1 a 64 recortes, con reintentos y cambio de controller. */
    public float[][] embed(byte[] modelo, List<byte[]> recortes) throws IOException, InterruptedException {
        int n = controladores.size();
        int actual = Math.floorMod(turno.getAndIncrement(), n);
        int fallos = 0;
        long limiteModelo = 0;
        long limiteOcupado = 0;
        int pausaOcupado = 50;
        List<String> causas = new ArrayList<>();
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Controlador c = controladores.get(actual);
            long reqId = siguienteReqId.getAndIncrement();
            String causa;
            try {
                Conexion con = c.conexion();
                Cable.Trama r = con.pedir(reqId, Cable.embed(reqId, modelo, recortes));
                switch (r.tipo()) {
                    case Cable.EMBED_RESULT -> {
                        float[][] v = validar(Cable.leerEmbedResult(r.carga()), modelo, recortes.size());
                        contadores.lotes.incrementAndGet();
                        return v;
                    }
                    case Cable.VERSION_NOT_LOADED -> {
                        Cable.leerVersionNotLoaded(r.carga());
                        contadores.sinModelo.incrementAndGet();
                        long ahora = System.nanoTime();
                        if (limiteModelo == 0) limiteModelo = ahora + op.esperaModeloMs * 1_000_000L;
                        else if (ahora - limiteModelo > 0) {
                            throw new Rendicion("el controller " + c + " no cargó el modelo "
                                    + Cable.hex(modelo) + " en " + op.esperaModeloMs + " ms");
                        }
                        Thread.sleep(op.reintentoModeloMs);
                        continue;
                    }
                    case Cable.BUSY -> {
                        Cable.leerBusy(r.carga());
                        contadores.ocupado.incrementAndGet();
                        long ahora = System.nanoTime();
                        if (limiteOcupado == 0) limiteOcupado = ahora + op.esperaOcupadoMs * 1_000_000L;
                        else if (ahora - limiteOcupado > 0) {
                            throw new Rendicion("los controllers siguen ocupados tras " + op.esperaOcupadoMs + " ms");
                        }
                        Thread.sleep(pausaOcupado);
                        pausaOcupado = Math.min(2 * pausaOcupado, 1000);
                        actual = (actual + 1) % n;
                        continue;
                    }
                    case Cable.ERROR -> {
                        Cable.Fallo f = Cable.leerError(r.carga());
                        causa = "ERROR " + f.codigo() + ": " + f.mensaje();
                    }
                    default -> causa = "respuesta inesperada de tipo " + r.tipo();
                }
            } catch (Rendicion e) {
                throw e;
            } catch (TimeoutException e) {
                causa = "plazo de " + op.plazoMs + " ms vencido";
            } catch (IOException e) {
                causa = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            contadores.fallos.incrementAndGet();
            causas.add(c + " " + causa);
            if (++fallos >= op.maxFallos) {
                throw new IOException("no se obtuvieron los embeddings tras " + fallos + " fallos: " + causas
                        + " (si son plazos vencidos, bajar --lote o subir --plazo-ms)");
            }
            actual = (actual + 1) % n;
            // Cuando ya fallaron todos, esperar un poco antes de insistir.
            if (fallos >= n) Thread.sleep((long) op.pausaFalloMs * (fallos - n + 1));
        }
    }

    /** Falla sin más reintentos. */
    private static final class Rendicion extends IOException {
        private static final long serialVersionUID = 1L;

        Rendicion(String m) {
            super(m);
        }
    }

    private static float[][] validar(Cable.ResultadoEmbed r, byte[] modelo, int n) throws IOException {
        if (!Arrays.equals(r.modelo(), modelo)) throw new IOException("EMBED_RESULT de otro modelo");
        if (r.vectores().length != n) throw new IOException("EMBED_RESULT con " + r.vectores().length + " vectores");
        for (float[] v : r.vectores()) {
            double s = 0;
            for (float x : v) s += (double) x * x;
            // También rechaza NaN: la comparación sale falsa.
            if (!(Math.abs(Math.sqrt(s) - 1) <= 1e-3)) {
                throw new IOException("vector de norma " + Math.sqrt(s) + " (debe ser 1)");
            }
        }
        return r.vectores();
    }

    @Override
    public void close() {
        for (Controlador c : controladores) c.cerrar();
        vigilante.shutdownNow();
    }

    private final class Controlador {
        private final String host;
        private final int puerto;
        private final Object candado = new Object();
        private Conexion conexion;
        private long noAntesDe = System.nanoTime();

        Controlador(String host, int puerto) {
            this.host = host;
            this.puerto = puerto;
        }

        Conexion conexion() throws IOException {
            synchronized (candado) {
                if (conexion != null && !conexion.rota) return conexion;
                if (System.nanoTime() - noAntesDe < 0) throw new IOException("sin conexión (fallo reciente)");
                try {
                    conexion = new Conexion(host, puerto);
                } catch (IOException e) {
                    // Evita que todos los pedidores esperen en fila el plazo de conexión de un nodo apagado.
                    noAntesDe = System.nanoTime() + 300_000_000L;
                    throw new IOException("no se pudo conectar: " + e.getMessage(), e);
                }
                return conexion;
            }
        }

        void cerrar() {
            synchronized (candado) {
                if (conexion != null) conexion.cerrar("cliente cerrado");
                conexion = null;
            }
        }

        @Override
        public String toString() {
            return host + ":" + puerto;
        }
    }

    private final class Conexion {
        private final Socket socket = new Socket();
        private final OutputStream salida;
        private final Object candadoEscritura = new Object();
        private final Map<Long, CompletableFuture<Cable.Trama>> pendientes = new ConcurrentHashMap<>();
        private volatile boolean rota;

        Conexion(String host, int puerto) throws IOException {
            DataInputStream entrada;
            try {
                socket.connect(new InetSocketAddress(host, puerto), op.conexionMs);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(op.conexionMs);
                salida = socket.getOutputStream();
                InputStream cruda = socket.getInputStream();
                entrada = new DataInputStream(new BufferedInputStream(cruda));
                Cable.escribir(salida, Cable.aiHello(op.idInstancia, op.corrida));
                // Hasta AI_WELCOME; lo demás (TRAIN_STATUS, tipos desconocidos) se ignora.
                Cable.Trama t = Cable.leer(entrada);
                while (t.tipo() != Cable.AI_WELCOME) t = Cable.leer(entrada);
                Cable.leerAiWelcome(t.carga());
                socket.setSoTimeout(0);
            } catch (IOException e) {
                socket.close();
                throw e;
            }
            DataInputStream in = entrada;
            Thread lector = new Thread(() -> leerSiempre(in), "lector-" + host + ":" + puerto);
            lector.setDaemon(true);
            lector.start();
        }

        private void leerSiempre(DataInputStream in) {
            try {
                while (true) {
                    Cable.Trama t = Cable.leer(in);
                    long reqId;
                    switch (t.tipo()) {
                        case Cable.EMBED_RESULT, Cable.VERSION_NOT_LOADED, Cable.BUSY -> reqId = u64(t.carga(), 0);
                        case Cable.ERROR -> reqId = u64(t.carga(), 2);
                        default -> {
                            continue;
                        }
                    }
                    // Respuestas tardías (plazo ya vencido) no están en el mapa y se descartan.
                    CompletableFuture<Cable.Trama> f = pendientes.remove(reqId);
                    if (f != null) f.complete(t);
                }
            } catch (IOException e) {
                cerrar("conexión caída: " + e);
            }
        }

        private long u64(byte[] b, int desde) throws IOException {
            if (b.length < desde + 8) throw new IOException("respuesta truncada");
            long v = 0;
            for (int i = desde; i < desde + 8; i++) v = (v << 8) | (b[i] & 0xFF);
            return v;
        }

        Cable.Trama pedir(long reqId, Cable.Trama peticion)
                throws IOException, InterruptedException, TimeoutException {
            CompletableFuture<Cable.Trama> f = new CompletableFuture<>();
            pendientes.put(reqId, f);
            try {
                // Se mira 'rota' después de registrar: o la vemos aquí o cerrar() ve la entrada.
                if (rota) throw new IOException("conexión caída");
                synchronized (candadoEscritura) {
                    // Los sockets no tienen plazo de escritura: lo pone el vigilante cerrando la conexión.
                    ScheduledFuture<?> guardia = vigilante.schedule(
                            () -> cerrar("escritura bloqueada"), op.plazoMs, TimeUnit.MILLISECONDS);
                    try {
                        Cable.escribir(salida, peticion);
                    } catch (IOException e) {
                        cerrar("fallo al escribir: " + e.getMessage());
                        throw e;
                    } finally {
                        guardia.cancel(false);
                    }
                }
                return f.get(op.plazoMs, TimeUnit.MILLISECONDS);
            } catch (ExecutionException e) {
                throw new IOException(e.getCause().getMessage(), e.getCause());
            } finally {
                pendientes.remove(reqId);
            }
        }

        void cerrar(String motivo) {
            rota = true;
            try {
                socket.close();
            } catch (IOException ignorada) {
                // cerrar un socket ya roto no aporta nada
            }
            for (CompletableFuture<Cable.Trama> f : pendientes.values()) f.completeExceptionally(new IOException(motivo));
        }
    }
}
