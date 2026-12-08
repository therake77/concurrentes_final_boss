package exactitudn;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AIController SIMULADO, solo para pruebas: habla {@code interfaces.md} §3 y devuelve embeddings
 * sintéticos deterministas (una proyección aleatoria fija de los píxeles). No hay red neuronal: sus
 * resultados no dicen nada de la exactitud del sistema.
 *
 * <p>Hilos: {@code sim-acepta} y uno {@code sim-conexion} por cliente (lee y responde en orden). La salida de
 * cada conexión se escribe bajo el candado de su {@code OutputStream}, porque las respuestas demoradas las
 * escribe otro hilo.
 *
 * <p>Uso suelto: {@code java -cp build exactitudn.SimuladorAI --puerto 7601 --id A [--carga-ms 700]}
 */
public final class SimuladorAI implements AutoCloseable {

    /** Fallos inyectables; cada contador dice cuántas de las próximas EMBED se tratan así. */
    public static final class Fallas {
        public final AtomicInteger sinModelo = new AtomicInteger();
        public final AtomicInteger ocupado = new AtomicInteger();
        public final AtomicInteger error = new AtomicInteger();
        public final AtomicInteger silencio = new AtomicInteger();
        public final AtomicInteger corte = new AtomicInteger();
        public final AtomicInteger vectorMalo = new AtomicInteger();
        public final AtomicInteger demora = new AtomicInteger();
        public volatile int demoraMs = 600;
        /** Si es mayor que 0, al recibir esa EMBED el controller entero se cae. */
        public volatile int caerEnLaEmbed;
        /** Envía tramas que nadie pidió (antes de AI_WELCOME y antes de cada respuesta). */
        public volatile boolean tramasNoPedidas;
        /** Lo que tarda en "cargar" un modelo que no se había pedido: mientras, VERSION_NOT_LOADED. */
        public volatile int cargaMs;
    }

    public final Fallas fallas = new Fallas();
    public final AtomicInteger embeds = new AtomicInteger();
    public final AtomicInteger recortes = new AtomicInteger();
    public volatile Cable.Saludo ultimoSaludo;

    private final String id;
    private final ServerSocket servidor;
    private final List<Socket> clientes = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, Long> cargas = new ConcurrentHashMap<>();
    private final Set<Thread> hilos = ConcurrentHashMap.newKeySet();

    public SimuladorAI(String id, int puerto, boolean soloLocal) throws IOException {
        this.id = id;
        servidor = new ServerSocket(puerto, 50, soloLocal ? InetAddress.getLoopbackAddress() : null);
        arrancar(this::aceptar, "sim-acepta-" + id);
    }

    public SimuladorAI(String id) throws IOException {
        this(id, 0, true);
    }

    public String direccion() {
        return "127.0.0.1:" + servidor.getLocalPort();
    }

    private void arrancar(Runnable r, String nombre) {
        Thread t = new Thread(r, nombre);
        t.setDaemon(true);
        hilos.add(t);
        t.start();
    }

    private void aceptar() {
        while (!servidor.isClosed()) {
            try {
                Socket s = servidor.accept();
                clientes.add(s);
                arrancar(() -> atender(s), "sim-conexion-" + id);
            } catch (IOException e) {
                return;
            }
        }
    }

    private void atender(Socket s) {
        try (s) {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            OutputStream out = s.getOutputStream();
            Cable.Trama hola = Cable.leer(in);
            if (hola.tipo() != Cable.AI_HELLO) return;
            ultimoSaludo = Cable.leerAiHello(hola.carga());
            noPedidas(out);
            enviar(out, Cable.aiWelcome(id, 3, 1));
            while (true) {
                Cable.Trama t = Cable.leer(in);
                if (t.tipo() != Cable.EMBED) continue;
                if (!responder(s, out, Cable.leerEmbed(t.carga()))) return;
            }
        } catch (IOException e) {
            // el cliente se fue
        } finally {
            clientes.remove(s);
        }
    }

    private static boolean gastar(AtomicInteger contador) {
        return contador.getAndUpdate(x -> x > 0 ? x - 1 : 0) > 0;
    }

    private boolean responder(Socket s, OutputStream out, Cable.Embed e) throws IOException {
        int numero = embeds.incrementAndGet();
        recortes.addAndGet(e.recortes().size());
        if (fallas.caerEnLaEmbed > 0 && numero >= fallas.caerEnLaEmbed) {
            close();
            return false;
        }
        if (gastar(fallas.corte)) {
            s.close();
            return false;
        }
        noPedidas(out);
        if (gastar(fallas.silencio)) return true;
        if (gastar(fallas.sinModelo) || cargando(e.modelo())) {
            enviar(out, Cable.versionNotLoaded(e.reqId(), e.modelo()));
        } else if (gastar(fallas.ocupado)) {
            enviar(out, Cable.busy(e.reqId()));
        } else if (gastar(fallas.error)) {
            enviar(out, Cable.error(99, e.reqId(), "fallo simulado"));
        } else {
            float[][] v = new float[e.recortes().size()][];
            for (int i = 0; i < v.length; i++) v[i] = embedding(e.recortes().get(i));
            if (gastar(fallas.vectorMalo)) v[0][0] += 2;
            Cable.Trama r = Cable.embedResult(e.reqId(), e.modelo(), v);
            if (gastar(fallas.demora)) {
                int ms = fallas.demoraMs;
                arrancar(() -> {
                    try {
                        Thread.sleep(ms);
                        enviar(out, r);
                    } catch (IOException | InterruptedException ignorada) {
                        // la conexión ya no está
                    }
                }, "sim-demora-" + id);
            } else {
                enviar(out, r);
            }
        }
        return true;
    }

    private boolean cargando(byte[] modelo) {
        if (fallas.cargaMs <= 0) return false;
        long listo = cargas.computeIfAbsent(Cable.hex(modelo), k -> System.nanoTime() + fallas.cargaMs * 1_000_000L);
        return System.nanoTime() - listo < 0;
    }

    private void noPedidas(OutputStream out) throws IOException {
        if (!fallas.tramasNoPedidas) return;
        // TRAIN_STATUS del ejemplo de §3, un tipo desconocido, y una respuesta con un reqId que no existe.
        enviar(out, new Cable.Trama(0x9A, Cable.deHex("000000000000000e 01 00000003 00000014 40200000 3ecccccd")));
        enviar(out, new Cable.Trama(0x7E, new byte[] {1, 2, 3}));
        enviar(out, Cable.busy(Long.MAX_VALUE));
    }

    private static void enviar(OutputStream out, Cable.Trama t) throws IOException {
        synchronized (out) {
            Cable.escribir(out, t);
        }
    }

    // ---------------------------------------------------------------- embedding sintético

    private static final byte[][] SIGNOS = signos();

    private static byte[][] signos() {
        Random azar = new Random(2026);
        byte[][] m = new byte[Cable.DIM][Cable.BYTES_RECORTE];
        for (byte[] fila : m) {
            for (int j = 0; j < fila.length; j++) fila[j] = (byte) (azar.nextBoolean() ? 1 : -1);
        }
        return m;
    }

    /** Proyección fija de los píxeles sin su media, normalizada a longitud 1. Determinista. */
    public static float[] embedding(byte[] recorte) {
        double media = 0;
        for (byte b : recorte) media += b & 0xFF;
        media /= recorte.length;
        float[] x = new float[recorte.length];
        for (int j = 0; j < x.length; j++) x[j] = (float) ((recorte[j] & 0xFF) - media);
        double[] p = new double[Cable.DIM];
        double norma = 0;
        for (int d = 0; d < Cable.DIM; d++) {
            byte[] fila = SIGNOS[d];
            float s = 0;
            for (int j = 0; j < x.length; j++) s += fila[j] * x[j];
            p[d] = s;
            norma += (double) s * s;
        }
        float[] v = new float[Cable.DIM];
        if (norma == 0) {
            v[0] = 1;
            return v;
        }
        norma = Math.sqrt(norma);
        for (int d = 0; d < Cable.DIM; d++) v[d] = (float) (p[d] / norma);
        return v;
    }

    @Override
    public void close() {
        try {
            servidor.close();
        } catch (IOException ignorada) {
            // ya cerrado
        }
        for (Socket s : clientes) {
            try {
                s.close();
            } catch (IOException ignorada) {
                // ya cerrado
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int puerto = 7601;
        int carga = 0;
        String id = "A";
        for (int i = 0; i + 1 < args.length; i += 2) {
            switch (args[i]) {
                case "--puerto" -> puerto = Integer.parseInt(args[i + 1]);
                case "--id" -> id = args[i + 1];
                case "--carga-ms" -> carga = Integer.parseInt(args[i + 1]);
                default -> throw new IllegalArgumentException("opción desconocida: " + args[i]);
            }
        }
        try (SimuladorAI s = new SimuladorAI(id, puerto, false)) {
            s.fallas.cargaMs = carga;
            System.out.println("AIController SIMULADO " + id + " en el puerto " + puerto
                    + " (embeddings sintéticos). Ctrl+C para terminar.");
            Thread.currentThread().join();
        }
    }
}
