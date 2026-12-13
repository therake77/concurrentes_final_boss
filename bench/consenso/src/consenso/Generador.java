package consenso;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAccumulator;

/**
 * Generador de carga (D-20). {@code conexiones} conexiones TCP concurrentes hablan el protocolo de clientes
 * ({@code interfaces.md} §2) con una ventana de {@code ventana} {@code SUBMIT} sin responder por conexión. Cada
 * transacción es UNA {@code DETECTION} sintética de tamaño fijo ({@link Cable#detectionSintetica}) con
 * {@code origen = bench-<8 hex>-<arranqueMs>} y {@code seq} creciente (idempotencia, §2.1).
 *
 * <p><b>Qué hace con las respuestas.</b> {@code SUBMIT_OK} confirma. {@code REDIRECT} (no lleva {@code reqId}) y la
 * pérdida de la conexión: la conexión se mueve al nodo indicado o al siguiente de la lista y se reenvían, con la
 * misma entrada, todas las que estaban sin responder (idempotente: un duplicado responde lo mismo que la original).
 * {@code ERROR 5} (sin quórum o líder desconocido): se reintenta la misma entrada con espera creciente
 * (25 ms, 50 ms, … hasta 500 ms). Cualquier otro {@code ERROR} con {@code reqId} se cuenta como rechazada y no se
 * reintenta.
 *
 * <p><b>Latencia</b> = del primer envío de la transacción (al búfer de salida) a su {@code SUBMIT_OK}; un
 * reintento NO reinicia el reloj. El generador es de ventana fija (lazo cerrado): con la ventana llena, la latencia
 * incluye la espera en cola del servidor y mide el sistema bajo saturación, no el costo de un solo commit.
 *
 * <p><b>Corte.</b> A los {@code corteNs} se detiene: lo confirmado hasta entonces y el tiempo transcurrido dan el
 * throughput parcial. Si no se confirma nada durante {@code estancadaNs} (0 = sin control) también se corta, marcado
 * como {@code ESTANCADA}.
 *
 * <p><b>Hilos.</b> Por conexión: un escritor ({@code gen-<i>}), que reclama transacciones, las envía y se ocupa de
 * reconectar, y un lector ({@code gen-lector-<i>}) por sesión TCP, que confirma, reintenta o rechaza. El hilo que
 * llama a {@link #ejecutar} vigila el corte. <b>Qué protege qué:</b>
 * <ul>
 *   <li>{@code tickets} (atómico): reparte los números de transacción entre conexiones; no hay candado.</li>
 *   <li>{@code lat[]} y {@code ack[]}: cada posición la escribe un solo hilo (el lector que confirma esa
 *       transacción); se leen solo después de unir los hilos.</li>
 *   <li>{@code enVuelo} (mapa concurrente por conexión): lo escribe el escritor y lo vacían el lector que contesta o
 *       el escritor al reencolar; {@code remove} decide quién se queda con cada transacción.</li>
 *   <li>{@code reintentos} (cola concurrente): lo llenan el lector y el escritor; la vacía el escritor.</li>
 *   <li>{@code ventana} (semáforo): un permiso por transacción reclamada y no resuelta; lo libera quien la
 *       confirma o rechaza.</li>
 *   <li>El flujo de salida de una sesión lo usa solo el escritor; el de entrada, solo el lector.</li>
 * </ul>
 */
public final class Generador {

    /** Por qué terminó la corrida. */
    public enum Corte {
        /** Se confirmó toda la carga. */
        NO,
        /** Se llegó al tiempo máximo. */
        TIEMPO,
        /** Pasó el plazo sin confirmar nada. */
        ESTANCADA
    }

    public record Parametros(List<Nodo> nodos, int conexiones, int ventana, long total, long corteNs, int cajas,
            long plazoRespuestaMs, long estancadaNs) {
        public Parametros {
            if (conexiones < 1) throw new IllegalArgumentException("conexiones >= 1");
            if (ventana < 1) throw new IllegalArgumentException("ventana >= 1");
            if (total < 1 || total > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("carga fuera de rango");
            if (nodos.isEmpty()) throw new IllegalArgumentException("sin nodos");
        }
    }

    public record Resultado(long total, long confirmadas, long rechazadas, long reintentos, long reconexiones,
            double segundos, Corte corte, long[] latenciasNs, long recuperacionNs, long silencioMaxNs, long inicioEpochMs,
            long[] acksNs, long inicioNs) {
        public double throughput() {
            return Estadisticas.throughput(confirmadas, segundos);
        }

        /** Proyección del tiempo de la carga completa; NaN si no hubo corte por tiempo o no se confirmó nada. */
        public double proyeccionSegundos() {
            if (corte != Corte.TIEMPO) return Double.NaN;
            return Estadisticas.proyeccionSegundos(total, confirmadas, segundos);
        }

        public double percentilMs(double p) {
            return Estadisticas.ms(Estadisticas.percentilOrdenado(latenciasNs, latenciasNs.length, p));
        }
    }

    /** Una transacción: su entrada fija y los tiempos de sus envíos. */
    private static final class Tx {
        final int ticket;
        final byte[] entrada;
        long primerEnvioNs;
        volatile long ultimoEnvioNs;
        int intentos;
        volatile long noAntesNs;

        Tx(int ticket, byte[] entrada) {
            this.ticket = ticket;
            this.entrada = entrada;
        }
    }

    private final Parametros p;
    private final long[] lat;
    private final long[] ack;
    private final AtomicLong tickets = new AtomicLong();
    private final AtomicLong confirmadas = new AtomicLong();
    private final AtomicLong rechazadas = new AtomicLong();
    private final AtomicLong reintentos = new AtomicLong();
    private final AtomicLong reconexiones = new AtomicLong();
    private final LongAccumulator ultimoAck = new LongAccumulator(Math::max, Long.MIN_VALUE);
    private final AtomicLong recuperacionNs = new AtomicLong(-1);
    private final CountDownLatch listas;
    private final CountDownLatch partida = new CountDownLatch(1);
    private final CountDownLatch terminadas;
    private final List<Conexion> conexiones = new ArrayList<>();
    private final long arranqueMs = System.currentTimeMillis();
    private final SecureRandom azar = new SecureRandom();
    private volatile boolean cortado;
    private volatile long inicioNs;
    /** Instante de la falla (referencia para la recuperación) y desde cuándo se cuentan envíos como posteriores. */
    private volatile long refFallaNs;
    private volatile long filtroFallaNs;
    private volatile Runnable alArrancar = () -> {};
    private volatile Runnable alTerminar = () -> {};
    private volatile String progreso = "";

    public Generador(Parametros p) {
        this.p = p;
        this.lat = new long[(int) p.total()];
        this.ack = new long[(int) p.total()];
        this.listas = new CountDownLatch(p.conexiones());
        this.terminadas = new CountDownLatch(p.conexiones());
    }

    /** Se llama justo antes de empezar a contar el tiempo (por ejemplo, para arrancar el muestreo de CPU). */
    public void alArrancar(Runnable r) {
        this.alArrancar = r;
    }

    /** Se llama al terminar de enviar, antes de calcular el resultado. */
    public void alTerminar(Runnable r) {
        this.alTerminar = r;
    }

    public long confirmadas() {
        return confirmadas.get();
    }

    public long total() {
        return p.total();
    }

    /** Anota el instante de una falla provocada: referencia para medir el tiempo hasta el siguiente commit. */
    public void falla(long refNs) {
        this.refFallaNs = refNs;
    }

    /**
     * Desde este instante, un envío cuenta como posterior a la falla; el primer {@code SUBMIT_OK} de un envío así
     * es el siguiente commit. Debe ser un instante en que el proceso ya no puede confirmar nada.
     */
    public void fallaConfirmada(long filtroNs) {
        this.filtroFallaNs = filtroNs;
    }

    /** Ejecuta la corrida y bloquea hasta que termine. */
    public Resultado ejecutar() throws InterruptedException {
        String[] ids = new String[p.conexiones()];
        List<Thread> hilos = new ArrayList<>();
        for (int i = 0; i < p.conexiones(); i++) {
            byte[] r = new byte[4];
            azar.nextBytes(r);
            ids[i] = "bench-" + Cable.hex(r);
            Conexion c = new Conexion(i, ids[i], p.nodos().get(i % p.nodos().size()));
            conexiones.add(c);
            Thread t = new Thread(c, "gen-" + i);
            t.setDaemon(true);
            hilos.add(t);
        }
        for (Thread t : hilos) t.start();
        // Las conexiones se abren y hacen un sondeo (un SUBMIT que termina en el nodo correcto) antes de empezar a
        // contar: el costo de encontrar al líder no entra en la medida.
        if (!listas.await(60, TimeUnit.SECONDS)) {
            System.err.println("aviso: no todas las conexiones estuvieron listas en 60 s; se sigue con las que hay");
        }
        long ini = System.nanoTime();
        inicioNs = ini;
        long inicioEpoch = System.currentTimeMillis();
        alArrancar.run();
        partida.countDown();

        Corte corte = Corte.NO;
        long deadline = ini + p.corteNs();
        long ultimoProgreso = ini;
        long vistas = 0;
        long finNs = 0;
        long ultimoInforme = ini;
        while (true) {
            if (terminadas.await(20, TimeUnit.MILLISECONDS)) break;
            long ahora = System.nanoTime();
            long c = confirmadas.get();
            if (c != vistas) {
                vistas = c;
                ultimoProgreso = ahora;
            }
            if (ahora - ultimoInforme >= 5_000_000_000L) {
                ultimoInforme = ahora;
                progreso = c + "/" + p.total() + " (" + Estadisticas.num(c / ((ahora - ini) / 1e9), 0) + " /s)";
                System.out.println("   ... " + progreso);
            }
            if (ahora >= deadline) {
                corte = Corte.TIEMPO;
                finNs = ahora;
                break;
            }
            if (p.estancadaNs() > 0 && ahora - ultimoProgreso >= p.estancadaNs()) {
                corte = Corte.ESTANCADA;
                finNs = ahora;
                break;
            }
        }
        if (corte != Corte.NO) {
            cortado = true;
            for (Conexion c : conexiones) c.cerrar();
        }
        for (Thread t : hilos) t.join(10_000);
        alTerminar.run();

        // Resultado: se cuenta lo registrado en los arreglos, que es lo que tienen sus latencias.
        int n = 0;
        long[] lats = new long[(int) p.total()];
        long[] acks = new long[(int) p.total()];
        for (int i = 0; i < lat.length; i++) {
            if (lat[i] > 0) {
                lats[n] = lat[i];
                acks[n] = ack[i];
                n++;
            }
        }
        lats = Arrays.copyOf(lats, n);
        acks = Arrays.copyOf(acks, n);
        Arrays.sort(lats);
        Arrays.sort(acks);
        long silencio = 0;
        for (int i = 1; i < n; i++) silencio = Math.max(silencio, acks[i] - acks[i - 1]);
        double seg;
        if (corte == Corte.NO) {
            long fin = ultimoAck.get();
            seg = (fin == Long.MIN_VALUE ? System.nanoTime() : fin) - ini;
        } else {
            seg = finNs - ini;
        }
        seg /= 1e9;
        return new Resultado(p.total(), n, rechazadas.get(), reintentos.get(), reconexiones.get(), seg, corte, lats,
                recuperacionNs.get(), silencio, inicioEpoch, acks, ini);
    }

    // ================================================================= una conexión

    private static final class Sesion {
        final Socket socket;
        final DataInputStream in;
        final BufferedOutputStream out;
        final long abiertaNs = System.nanoTime();
        volatile boolean muerta;
        int sinVaciar;

        Sesion(Socket socket, DataInputStream in, BufferedOutputStream out) {
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        void cerrar() {
            muerta = true;
            try {
                socket.close();
            } catch (IOException e) {
                // ya cerrado
            }
        }
    }

    private final class Conexion implements Runnable {
        final int indice;
        final String idCliente;
        final String origen;
        final ConcurrentHashMap<Long, Tx> enVuelo = new ConcurrentHashMap<>();
        final Queue<Tx> colaReintentos = new ConcurrentLinkedQueue<>();
        final Semaphore ventana = new Semaphore(p.ventana());
        final AtomicInteger pendientes = new AtomicInteger();
        volatile Nodo destino;
        volatile Cable.Redireccion redirigido;
        volatile Sesion sesion;
        long seq;
        long reqId;
        int rotacion;

        Conexion(int indice, String idCliente, Nodo destino) {
            this.indice = indice;
            this.idCliente = idCliente;
            this.origen = idCliente + "-" + arranqueMs;
            this.destino = destino;
            this.rotacion = indice % p.nodos().size();
        }

        void cerrar() {
            Sesion s = sesion;
            if (s != null) s.cerrar();
        }

        @Override
        public void run() {
            try {
                Sesion s = abrir(true);
                sesion = s;
                listas.countDown();
                partida.await();
                while (!cortado) {
                    s = sesion;
                    if (s == null || s.muerta) {
                        reencolarEnVuelo();
                        Cable.Redireccion r = redirigido;
                        if (r != null) {
                            redirigido = null;
                            destino = nodoDe(r);
                            Thread.sleep(5);
                        }
                        sesion = abrir(false);
                        if (sesion == null) break;
                        continue;
                    }
                    Tx t = siguiente(s);
                    if (t == null) {
                        if (terminada()) break;
                        continue;
                    }
                    enviar(s, t);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                listas.countDown();
                cerrar();
                terminadas.countDown();
            }
        }

        boolean terminada() {
            return tickets.get() >= p.total() && pendientes.get() == 0;
        }

        // ------------------------------------------------------------ conexión

        private Nodo nodoDe(Cable.Redireccion r) {
            for (int i = 0; i < p.nodos().size(); i++) {
                Nodo n = p.nodos().get(i);
                if (n.id() == r.idNodo()) {
                    rotacion = i;
                    // La dirección que el nodo da de sí mismo manda (es la que usaría cualquier cliente).
                    return new Nodo(r.idNodo(), r.host(), r.puertoClientes(), n.puertoConsenso(), n.puertoArchivos());
                }
            }
            return new Nodo(r.idNodo(), r.host(), r.puertoClientes(), 0, 0);
        }

        private void siguienteNodo() {
            rotacion = (rotacion + 1) % p.nodos().size();
            destino = p.nodos().get(rotacion);
        }

        /**
         * Abre una sesión con {@code CLIENT_HELLO}. Con {@code sondeo}, envía además una transacción de prueba (una
         * {@code DETECTION} sintética más, no contada) que sigue los {@code REDIRECT} hasta confirmarse: así la
         * conexión queda en el nodo que acepta propuestas antes de que empiece el reloj. {@code null} si se cortó.
         */
        private Sesion abrir(boolean sondeo) throws InterruptedException {
            int fallos = 0;
            while (!cortado) {
                Nodo n = destino;
                Sesion s = null;
                try {
                    Socket sock = new Socket();
                    sock.setTcpNoDelay(true);
                    sock.connect(new InetSocketAddress(n.host(), n.puertoClientes()), 2000);
                    sock.setSoTimeout((int) Math.min(Integer.MAX_VALUE, Math.max(1000, p.plazoRespuestaMs())));
                    s = new Sesion(sock, new DataInputStream(new BufferedInputStream(sock.getInputStream(), 1 << 16)),
                            new BufferedOutputStream(sock.getOutputStream(), 1 << 16));
                    Cable.escribir(s.out, Cable.clientHello(++reqId, idCliente, Cable.PAPEL_BANCO));
                    s.out.flush();
                    while (true) {
                        Cable.Trama t = Cable.leer(s.in);
                        if (t.tipo() == Cable.CLIENT_WELCOME) {
                            Cable.leerBienvenida(t.carga());
                            break;
                        }
                        if (t.tipo() == Cable.ERROR) throw new IOException("ERROR al saludar: " + Cable.leerError(t.carga()));
                    }
                    if (sondeo) {
                        Cable.Redireccion r = sondear(s);
                        if (r != null) {
                            s.cerrar();
                            destino = nodoDe(r);
                            reconexiones.incrementAndGet();
                            Thread.sleep(5);
                            continue;
                        }
                    }
                    final Sesion viva = s;
                    Thread lector = new Thread(() -> leer(viva), "gen-lector-" + indice);
                    lector.setDaemon(true);
                    lector.start();
                    return s;
                } catch (IOException e) {
                    if (s != null) s.cerrar();
                    fallos++;
                    reconexiones.incrementAndGet();
                    siguienteNodo();
                    if (fallos > 600) {
                        System.err.println("conexión " + indice + ": no logro abrir sesión (" + e + ")");
                        return null;
                    }
                    Thread.sleep(50 + (indice % 5) * 10L);
                }
            }
            return null;
        }

        /** Un SUBMIT síncrono; devuelve el REDIRECT recibido o {@code null} si se confirmó. */
        private Cable.Redireccion sondear(Sesion s) throws IOException, InterruptedException {
            byte[] entrada = Cable.detectionSintetica(origen, ++seq, System.currentTimeMillis(), p.cajas());
            long fin = System.nanoTime() + 30_000_000_000L;
            while (!cortado && System.nanoTime() < fin) {
                long id = ++reqId;
                Cable.escribir(s.out, Cable.submit(id, entrada));
                s.out.flush();
                while (true) {
                    Cable.Trama t = Cable.leer(s.in);
                    if (t.tipo() == Cable.SUBMIT_OK) {
                        if (Cable.leerSubmitOk(t.carga()).reqId() == id) return null;
                    } else if (t.tipo() == Cable.REDIRECT) {
                        return Cable.leerRedireccion(t.carga());
                    } else if (t.tipo() == Cable.ERROR) {
                        Cable.Fallo f = Cable.leerError(t.carga());
                        if (f.codigo() == Cable.ERROR_SIN_QUORUM) {
                            Thread.sleep(100);
                            break; // vuelve a enviar la misma entrada
                        }
                        throw new IOException("el sondeo recibió " + f);
                    }
                }
            }
            if (cortado) return null;
            throw new IOException("el sondeo no se confirmó en 30 s");
        }

        // ------------------------------------------------------------ envío

        /** Siguiente transacción a enviar: un reintento ya vencido, o una nueva si hay lugar en la ventana. */
        private Tx siguiente(Sesion s) throws InterruptedException {
            Tx r = colaReintentos.peek();
            if (r != null && r.noAntesNs <= System.nanoTime()) {
                colaReintentos.poll();
                return r;
            }
            if (tickets.get() < p.total()) {
                if (!ventana.tryAcquire()) {
                    vaciar(s);
                    if (!ventana.tryAcquire(5, TimeUnit.MILLISECONDS)) return null;
                }
                long k = tickets.getAndIncrement();
                if (k >= p.total()) {
                    ventana.release();
                    return null;
                }
                pendientes.incrementAndGet();
                byte[] e = Cable.detectionSintetica(origen, ++seq, System.currentTimeMillis(), p.cajas());
                return new Tx((int) k, e);
            }
            vaciar(s);
            Thread.sleep(1);
            return null;
        }

        private void enviar(Sesion s, Tx t) {
            long id = ++reqId;
            long ahora = System.nanoTime();
            if (t.primerEnvioNs == 0) t.primerEnvioNs = ahora;
            t.ultimoEnvioNs = ahora;
            enVuelo.put(id, t);
            try {
                Cable.escribir(s.out, Cable.submit(id, t.entrada));
                if (++s.sinVaciar >= 32) vaciar(s);
            } catch (IOException e) {
                s.cerrar();
            }
        }

        private void vaciar(Sesion s) {
            if (s.sinVaciar == 0) return;
            s.sinVaciar = 0;
            try {
                s.out.flush();
            } catch (IOException e) {
                s.cerrar();
            }
        }

        /** Todo lo que estaba sin responder en la sesión que murió se reenvía (misma entrada, idempotente). */
        private void reencolarEnVuelo() {
            for (Long k : new ArrayList<>(enVuelo.keySet())) {
                Tx t = enVuelo.remove(k);
                if (t != null) {
                    t.noAntesNs = 0;
                    colaReintentos.add(t);
                    reintentos.incrementAndGet();
                }
            }
        }

        // ------------------------------------------------------------ lectura

        private void leer(Sesion s) {
            try {
                while (!s.muerta && !cortado) {
                    Cable.Trama t;
                    try {
                        t = Cable.leer(s.in);
                    } catch (SocketTimeoutException e) {
                        if (!enVuelo.isEmpty()) {
                            s.cerrar(); // lo enviado no se contesta: se reenvía por otra sesión
                            return;
                        }
                        continue;
                    }
                    switch (t.tipo()) {
                        case Cable.SUBMIT_OK:
                            confirmar(Cable.leerSubmitOk(t.carga()).reqId());
                            break;
                        case Cable.ERROR: {
                            Cable.Fallo f = Cable.leerError(t.carga());
                            if (f.reqId() == 0) break;
                            Tx x = enVuelo.remove(f.reqId());
                            if (x == null) break;
                            if (f.codigo() == Cable.ERROR_SIN_QUORUM) {
                                long esperaMs = Math.min(500, 25L << Math.min(x.intentos, 5));
                                x.intentos++;
                                x.noAntesNs = System.nanoTime() + esperaMs * 1_000_000L;
                                colaReintentos.add(x);
                                reintentos.incrementAndGet();
                            } else {
                                rechazadas.incrementAndGet();
                                pendientes.decrementAndGet();
                                ventana.release();
                            }
                            break;
                        }
                        case Cable.REDIRECT:
                            redirigido = Cable.leerRedireccion(t.carga());
                            reconexiones.incrementAndGet();
                            s.cerrar();
                            return;
                        default:
                            break; // otros tipos no se esperan: se ignoran
                    }
                }
            } catch (IOException e) {
                s.cerrar();
            }
        }

        private void confirmar(long id) {
            Tx t = enVuelo.remove(id);
            if (t == null) return;
            long ahora = System.nanoTime();
            if (!cortado) {
                lat[t.ticket] = Math.max(1, ahora - t.primerEnvioNs);
                ack[t.ticket] = ahora;
                confirmadas.incrementAndGet();
                ultimoAck.accumulate(ahora);
                long f = filtroFallaNs;
                if (f != 0 && t.ultimoEnvioNs > f) recuperacionNs.compareAndSet(-1, ahora - refFallaNs);
            }
            pendientes.decrementAndGet();
            ventana.release();
        }
    }
}
