package consola.central;

import consola.protocolo.Mensaje;
import consola.protocolo.Trama;
import consola.protocolo.Tramas;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Servidor de la consola: acepta a los agentes (D-17: ellos se conectan a la consola), valida su {@code AG_HELLO} y
 * guarda el registro de agentes conectados.
 *
 * <p>Hilos: {@code consola-aceptar} (accept) y un {@code consola-agente-<pc>} por agente (lee sus respuestas). Los
 * hilos que dan órdenes (CLI, GUI) llaman a {@link #agente} y a {@link ConexionAgente#pedir}.
 *
 * <p>Candados: {@code registro} protege {@code agentes} y es el monitor donde {@link #esperarAgentes} espera los
 * altas; se toma solo para consultar o modificar el mapa (nunca durante E/S). {@code oyentes} es una lista de copia
 * al escribir.
 */
public final class Consola implements AutoCloseable {
    private final int puertoSolicitado;
    private final byte[] token;
    private final Consumer<String> log;
    private final Object registro = new Object();
    private final Map<String, ConexionAgente> agentes = new TreeMap<>();
    private final List<Runnable> oyentes = new CopyOnWriteArrayList<>();
    private ServerSocket servidor;
    private volatile boolean cerrada;

    public Consola(int puerto, String token, Consumer<String> log) {
        this.puertoSolicitado = puerto;
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.log = log;
    }

    /** Abre el puerto y empieza a aceptar. Con puerto 0 se elige uno libre (ver {@link #puerto()}). */
    public void iniciar() throws IOException {
        servidor = new ServerSocket();
        servidor.setReuseAddress(true);
        servidor.bind(new InetSocketAddress(puertoSolicitado));
        Thread t = new Thread(this::aceptar, "consola-aceptar");
        t.setDaemon(true);
        t.start();
    }

    public int puerto() {
        return servidor.getLocalPort();
    }

    /** Se avisa (en un hilo de la consola) cada vez que un agente entra o sale. */
    public void alCambiarAgentes(Runnable r) {
        oyentes.add(r);
    }

    private void aceptar() {
        while (!cerrada) {
            try {
                Socket s = servidor.accept();
                Thread t = new Thread(() -> atender(s), "consola-agente-nuevo");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (!cerrada) log.accept("error al aceptar: " + e.getMessage());
            }
        }
    }

    private void atender(Socket s) {
        ConexionAgente c = null;
        try {
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoTimeout(5000); // el saludo debe llegar pronto
            Tramas tramas = new Tramas(s.getInputStream(), s.getOutputStream());
            Trama t = tramas.leer();
            Mensaje m = Mensaje.decodificar(t);
            if (!(m instanceof Mensaje.Hello h)) {
                tramas.escribir(new Mensaje.Error(Mensaje.Error.MAL_FORMADA, 0, "se esperaba AG_HELLO"));
                s.close();
                return;
            }
            if (!MessageDigest.isEqual(token, h.token().getBytes(StandardCharsets.UTF_8))) {
                log.accept("agente «" + h.idPc() + "» rechazado: token inválido");
                tramas.escribir(new Mensaje.Error(Mensaje.Error.TOKEN_INVALIDO, 0, "token inválido"));
                s.close();
                return;
            }
            if (!h.idPc().matches("[A-Za-z0-9._-]{1,32}")) {
                tramas.escribir(new Mensaje.Error(Mensaje.Error.MAL_FORMADA, 0, "idPc inválido"));
                s.close();
                return;
            }
            s.setSoTimeout(0);
            c = new ConexionAgente(h.idPc(), h.so(), h.roles(), s, tramas);
            ConexionAgente anterior;
            synchronized (registro) {
                anterior = agentes.put(c.idPc, c);
                registro.notifyAll();
            }
            if (anterior != null) anterior.cerrar(); // un agente que reconecta reemplaza a su conexión vieja
            tramas.escribir(new Mensaje.Ok(0)); // bienvenida
            log.accept("agente " + c.idPc + " (" + c.so + ") conectado; roles " + c.roles);
            avisar();
            Thread.currentThread().setName("consola-agente-" + c.idPc);
            c.leer();
        } catch (IOException e) {
            // saludo fallido o conexión caída
        } finally {
            if (c != null) {
                c.cerrar();
                boolean quito = false;
                synchronized (registro) {
                    if (agentes.get(c.idPc) == c) {
                        agentes.remove(c.idPc);
                        quito = true;
                    }
                }
                if (quito) {
                    log.accept("agente " + c.idPc + " desconectado");
                    avisar();
                }
            } else {
                try {
                    s.close();
                } catch (IOException ignorado) {
                    // nada
                }
            }
        }
    }

    private void avisar() {
        for (Runnable r : oyentes) r.run();
    }

    public ConexionAgente agente(String pc) {
        synchronized (registro) {
            ConexionAgente c = agentes.get(pc);
            return c != null && c.abierta() ? c : null;
        }
    }

    public List<ConexionAgente> agentes() {
        synchronized (registro) {
            return new ArrayList<>(agentes.values());
        }
    }

    /** Espera hasta que todos los {@code pcs} estén conectados; devuelve los que faltan (vacío = todos). */
    public List<String> esperarAgentes(Collection<String> pcs, long timeoutMs) throws InterruptedException {
        long fin = System.currentTimeMillis() + timeoutMs;
        synchronized (registro) {
            while (true) {
                List<String> faltan = new ArrayList<>();
                for (String pc : pcs) {
                    ConexionAgente c = agentes.get(pc);
                    if (c == null || !c.abierta()) faltan.add(pc);
                }
                long resto = fin - System.currentTimeMillis();
                if (faltan.isEmpty() || resto <= 0) return faltan;
                registro.wait(Math.min(resto, 500));
            }
        }
    }

    @Override
    public void close() {
        cerrada = true;
        try {
            if (servidor != null) servidor.close();
        } catch (IOException ignorado) {
            // cerrando
        }
        for (ConexionAgente c : agentes()) c.cerrar();
    }
}
