package consola.agente;

import consola.protocolo.Mensaje;
import consola.protocolo.ProtocoloException;
import consola.protocolo.Trama;
import consola.protocolo.Tramas;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Agente de despliegue de una PC (D-17): se conecta a la consola, se presenta con {@code AG_HELLO} y ejecuta sus
 * órdenes sobre los roles de su lista blanca.
 *
 * <p>Hilos:
 * <ul>
 *   <li>{@code agente-conexion}: bucle de conexión con reintento (espera exponencial de 0,5 s a 10 s) y lectura de
 *       tramas de la consola. Es el único que lee del socket.</li>
 *   <li>{@code agente-cmd-N}: pool de hilos demonio que ejecutan los comandos (matar o detener pueden tardar
 *       segundos y el lector no debe bloquearse). Responden por {@link Tramas#escribir}, que es atómico.</li>
 *   <li>Los del {@link GestorProcesos} (muestreador y lectores de salida).</li>
 * </ul>
 * Candados: {@code conexion} (volatile) apunta a la conexión vigente; no hay otro estado compartido propio. Los
 * procesos sobreviven a una caída de la conexión: al reconectar la consola vuelve a preguntar con {@code AG_STATUS}.
 */
public final class Agente {
    private final ConfigAgente config;
    private final GestorProcesos gestor;
    private final Consumer<String> log;
    private final ExecutorService comandos = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "agente-cmd");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean parar;
    private volatile Socket socketActual;
    private volatile boolean conectado;
    private Thread hiloConexion;

    public Agente(ConfigAgente config, Consumer<String> log) {
        this.config = config;
        this.gestor = new GestorProcesos(config);
        this.log = log;
    }

    public GestorProcesos gestor() {
        return gestor;
    }

    public boolean conectado() {
        return conectado;
    }

    /** Arranca el hilo de conexión y vuelve. */
    public void iniciar() {
        hiloConexion = new Thread(this::bucleConexion, "agente-conexion");
        hiloConexion.setDaemon(false);
        hiloConexion.start();
    }

    /** Cierra la conexión; con {@code matar_al_salir}, mata a los procesos que lanzó. */
    public void cerrar() {
        parar = true;
        Socket s = socketActual;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignorado) {
                // cerrando
            }
        }
        if (hiloConexion != null) hiloConexion.interrupt();
        if (config.matarAlSalir) gestor.cerrar();
    }

    public void esperar() throws InterruptedException {
        if (hiloConexion != null) hiloConexion.join();
    }

    private void bucleConexion() {
        long espera = 500;
        while (!parar) {
            long t0 = System.currentTimeMillis();
            try {
                sesion();
            } catch (IOException e) {
                if (!parar) log.accept("conexión con la consola perdida: " + e.getMessage());
            } finally {
                conectado = false;
            }
            if (parar) break;
            // Una sesión que duró más de 10 s era buena: la espera vuelve a empezar.
            if (System.currentTimeMillis() - t0 > 10_000) espera = 500;
            try {
                Thread.sleep(espera + (long) (Math.random() * 200));
            } catch (InterruptedException e) {
                break;
            }
            espera = Math.min(espera * 2, 10_000);
        }
    }

    private void sesion() throws IOException {
        try (Socket s = new Socket()) {
            socketActual = s;
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.connect(new InetSocketAddress(config.consolaHost, config.consolaPuerto), 3000);
            Tramas tramas = new Tramas(s.getInputStream(), s.getOutputStream());
            tramas.escribir(new Mensaje.Hello(config.idPc, config.so, config.token, gestor.rolesPermitidos()));
            s.setSoTimeout(5000);
            Mensaje bienvenida = Mensaje.decodificar(tramas.leer());
            s.setSoTimeout(0);
            if (bienvenida instanceof Mensaje.Error e) {
                throw new IOException("la consola rechazó el saludo: " + e.mensaje() + " (código " + e.codigo() + ")");
            }
            if (!(bienvenida instanceof Mensaje.Ok ok) || ok.reqId() != 0)
                throw new ProtocoloException("se esperaba AG_OK 0 de bienvenida y llegó " + bienvenida);
            conectado = true;
            log.accept("conectado a la consola " + config.consolaHost + ":" + config.consolaPuerto + " como " + config.idPc);
            while (!parar) {
                Trama t = tramas.leer();
                Mensaje m;
                try {
                    m = Mensaje.decodificar(t);
                } catch (ProtocoloException e) {
                    // interfaces.md §1: carga mal formada → ERROR 1 si la petición lleva reqId; si no, se ignora
                    long req = Mensaje.reqIdDe(t);
                    if (req != 0) tramas.escribir(new Mensaje.Error(Mensaje.Error.MAL_FORMADA, req, e.getMessage()));
                    continue;
                }
                if (m == null) continue; // tipo desconocido: se ignora
                comandos.execute(() -> atender(tramas, m));
            }
        } finally {
            socketActual = null;
        }
    }

    /** Ejecuta un comando y responde {@code AG_OK}, la respuesta propia del comando o {@code ERROR}. */
    void atender(Tramas tramas, Mensaje m) {
        Mensaje resp;
        try {
            resp = ejecutar(m);
        } catch (ErrorAgente e) {
            log.accept("rechazado " + m.getClass().getSimpleName() + ": " + e.getMessage());
            resp = new Mensaje.Error(e.codigo, m.reqId(), e.getMessage());
        } catch (RuntimeException e) {
            resp = new Mensaje.Error(Mensaje.Error.INTERNO, m.reqId(), "error interno: " + e);
        }
        if (resp == null) return;
        try {
            tramas.escribir(resp);
        } catch (IOException e) {
            // la conexión cayó; la consola reintentará
        }
    }

    /** Lógica de cada comando (separada del socket para poder probarla). {@code null} = sin respuesta. */
    Mensaje ejecutar(Mensaje m) throws ErrorAgente {
        if (m instanceof Mensaje.Start s) {
            gestor.iniciar(s.rol(), s.algoritmo(), s.corrida(), s.args());
            log.accept("iniciado " + s.rol() + " (algoritmo «" + s.algoritmo() + "», corrida «" + s.corrida() + "»)");
            return new Mensaje.Ok(s.reqId());
        } else if (m instanceof Mensaje.Kill k) {
            gestor.matar(k.rol());
            log.accept("matado " + k.rol());
            return new Mensaje.Ok(k.reqId());
        } else if (m instanceof Mensaje.Stop s) {
            gestor.detener(s.rol());
            log.accept("detenido " + s.rol());
            return new Mensaje.Ok(s.reqId());
        } else if (m instanceof Mensaje.Restart r) {
            gestor.reiniciar(r.rol());
            log.accept("reiniciado " + r.rol());
            return new Mensaje.Ok(r.reqId());
        } else if (m instanceof Mensaje.Status s) {
            return new Mensaje.StatusResp(s.reqId(), gestor.estado());
        } else if (m instanceof Mensaje.Logs l) {
            List<String> ls = gestor.logs(l.rol(), l.lineas());
            return new Mensaje.LogsResp(l.reqId(), ls);
        }
        // Hello, respuestas y errores no son comandos para un agente: se ignoran.
        return null;
    }
}
