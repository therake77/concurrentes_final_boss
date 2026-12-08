package vigia.nucleo;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * La sesión del vigilante (interfaces.md §2.3): catálogo, historial reciente, suscripción y cambio de instancia sin
 * perder ni repetir filas (D-30). Se reconecta sola hasta {@link #close()}.
 *
 * <p>Cambia de instancia cuando: la conexión cae; no llega nada en {@code plazos.silencio} aunque el socket siga
 * abierto (se envía {@code PING} cada {@code plazos.latido}); faltan índices; o la instancia contesta pero no entrega
 * entradas que otra ya había confirmado un sondeo antes.
 *
 * <p><b>Hilos:</b> {@code vigia-sesion} conecta, lee y es el único que escribe en el {@link ModeloVigilante};
 * {@code vigia-reloj} (2 hilos) envía los {@code PING} y hace el sondeo. <b>Candados:</b> el de escritura de
 * {@link Conexion} (sesión y latido escriben en el mismo socket) y el monitor del modelo. La lista de direcciones es
 * {@code CopyOnWriteArrayList}; lo demás que cruza hilos es {@code volatile}.
 */
public final class SesionVigilante implements AutoCloseable {
    /** Cuántos índices hacia atrás se piden para llenar la tabla al empezar. */
    public static final int HISTORIAL_INICIAL = 500;
    private static final int PAGINA = 5000;

    /** Para la interfaz y las pruebas. Los métodos llegan en hilos de la sesión. */
    public interface Escucha {
        default void estado(Estado e) {}

        /** Después de aplicar cada entrada del log, en orden. */
        default void entrada(long indice, byte[] entrada) {}
    }

    /** Situación de la conexión. Inmutable. */
    public static final class Estado {
        public final boolean conectado;
        public final Direccion instancia;
        public final int idNodo;
        public final String corrida;
        public final String algoritmo;
        public final String detalle;

        private Estado(boolean conectado, Direccion instancia, int idNodo, String corrida, String algoritmo,
                String detalle) {
            this.conectado = conectado;
            this.instancia = instancia;
            this.idNodo = idNodo;
            this.corrida = corrida;
            this.algoritmo = algoritmo;
            this.detalle = detalle;
        }
    }

    private final Plazos plazos;
    private final ModeloVigilante modelo;
    private final String idCliente;
    private final Escucha escucha;
    private final CopyOnWriteArrayList<Direccion> candidatos;
    private final int configuradas;
    private final Thread hilo;
    private final ScheduledExecutorService reloj;

    private volatile boolean cerrada;
    private volatile boolean suscrita;
    private volatile boolean recargaPedida;
    private volatile Conexion conexion;
    private volatile Estado estado;
    private volatile int actual;
    /** Instancia elegida por el sondeo para la próxima conexión, o -1. */
    private volatile int salto = -1;
    private volatile String motivoSalto;
    private volatile long ultimoEventoNs;
    /** Índice confirmado que mostró otra instancia en el sondeo anterior, o -1. */
    private volatile long marca = -1;
    private int cursorSondeo;
    private long reqIds;

    public SesionVigilante(List<Direccion> instancias, String idCliente, ModeloVigilante modelo, Plazos plazos,
            Escucha escucha) {
        if (instancias.isEmpty()) throw new IllegalArgumentException("no hay instancias");
        this.candidatos = new CopyOnWriteArrayList<>(instancias);
        this.configuradas = instancias.size();
        this.idCliente = idCliente;
        this.modelo = modelo;
        this.plazos = plazos;
        this.escucha = escucha == null ? new Escucha() {} : escucha;
        this.estado = new Estado(false, instancias.get(0), 0, "", "", "sin iniciar");
        this.hilo = new Thread(this::correr, "vigia-sesion");
        hilo.setDaemon(true);
        ThreadFactory fabrica = r -> {
            Thread t = new Thread(r, "vigia-reloj");
            t.setDaemon(true);
            return t;
        };
        ScheduledThreadPoolExecutor ejecutor = new ScheduledThreadPoolExecutor(2, fabrica);
        ejecutor.setRemoveOnCancelPolicy(true);
        this.reloj = ejecutor;
    }

    public void iniciar() {
        hilo.start();
        reloj.scheduleWithFixedDelay(this::sondear, plazos.sondeo, plazos.sondeo, TimeUnit.MILLISECONDS);
    }

    public Estado estado() {
        return estado;
    }

    public ModeloVigilante modelo() {
        return modelo;
    }

    /** Vuelve a cargar catálogo e historial desde cero. */
    public void recargar() {
        recargaPedida = true;
        Conexion c = conexion;
        if (c != null) c.close();
    }

    @Override
    public void close() {
        cerrada = true;
        reloj.shutdownNow();
        hilo.interrupt();
        Conexion c = conexion;
        if (c != null) c.close();
    }

    // ------------------------------------------------------------------ hilo de la sesión

    private void correr() {
        long espera = plazos.esperaMinima;
        int fallos = 0;
        while (!cerrada) {
            Direccion d = candidatos.get(actual % candidatos.size());
            String motivo = "conexión cerrada";
            try {
                atender(d);
            } catch (SocketTimeoutException e) {
                motivo = "la instancia " + d + " no responde";
            } catch (ConnectException | NoRouteToHostException | UnknownHostException e) {
                motivo = "no se puede conectar con " + d;
            } catch (EOFException e) {
                motivo = d + " cerró la conexión";
            } catch (IOException | ErrorRemoto | ModeloVigilante.Brecha e) {
                motivo = d + ": " + e.getMessage();
            } catch (RuntimeException e) {
                motivo = d + ": error inesperado " + e;
            }
            boolean estuvo = suscrita;
            suscrita = false;
            if (cerrada) break;
            if (motivoSalto != null) {
                motivo = motivoSalto;
                motivoSalto = null;
            }
            informar(new Estado(false, d, 0, modelo.corrida(), "", motivo));
            if (estuvo) {
                fallos = 0;
                espera = plazos.esperaMinima;
            } else {
                fallos++;
            }
            int s = salto;
            salto = -1;
            actual = s >= 0 ? s : (actual + 1) % candidatos.size();
            // Una pausa por cada vuelta entera sin suerte, no entre instancia e instancia.
            if (fallos > 0 && fallos % candidatos.size() == 0) {
                try {
                    Thread.sleep(espera);
                } catch (InterruptedException e) {
                    break;
                }
                espera = Math.min(espera * 2, plazos.esperaMaxima);
            }
        }
    }

    /** Una conexión de principio a fin; solo termina con una excepción o al cerrar la sesión. */
    private void atender(Direccion d) throws IOException, ErrorRemoto, ModeloVigilante.Brecha {
        informar(new Estado(false, d, 0, modelo.corrida(), "", "conectando con " + d + "…"));
        ScheduledFuture<?> latidos = null;
        try (Conexion c = Conexion.abrir(d.host, d.puertoClientes, plazos.conexion, plazos.respuesta)) {
            conexion = c;
            if (cerrada) return;
            if (recargaPedida) {
                recargaPedida = false;
                modelo.reiniciar();
            }
            c.enviar(Tipos.STATE_REQ, new byte[0]);
            c.enviar(Tipos.CLIENT_HELLO, Mensajes.clientHello(++reqIds, idCliente, Tipos.PAPEL_VIGILANTE));
            Mensajes.EstadoNodo nodo = Mensajes.stateResp(esperar(c, Tipos.STATE_RESP).carga);
            Mensajes.Bienvenida b = Mensajes.clientWelcome(esperar(c, Tipos.CLIENT_WELCOME).carga);
            aprender(b.instancias);
            // Otra corrida es otro log: los índices guardados ya no significan nada.
            if (modelo.iniciado() && !modelo.corrida().equals(nodo.corrida)) modelo.reiniciar();
            if (!modelo.iniciado()) cargar(c, nodo.corrida);
            suscribir(c, d);
            ultimoEventoNs = System.nanoTime();
            marca = -1;
            suscrita = true;
            informar(new Estado(true, d, b.idNodo, nodo.corrida, nodo.nombreAlgoritmo(), ""));
            c.plazoLectura(plazos.silencio);
            latidos = reloj.scheduleWithFixedDelay(() -> latir(c), plazos.latido, plazos.latido, TimeUnit.MILLISECONDS);
            while (!cerrada) {
                Trama t = c.leer();
                if (t.tipo == Tipos.EVENT) recibir(Mensajes.evento(t.carga));
                else if (t.tipo == Tipos.PING) c.enviar(Tipos.PONG, t.carga);
                // PONG y cualquier otra trama solo prueban que la instancia sigue ahí
            }
        } finally {
            if (latidos != null) latidos.cancel(false);
            conexion = null;
        }
    }

    private void cargar(Conexion c, String corrida) throws IOException, ErrorRemoto, ModeloVigilante.Brecha {
        c.enviar(Tipos.CATALOG_REQ, Mensajes.catalogReq(++reqIds));
        Mensajes.Catalogo cat = Mensajes.catalog(esperar(c, Tipos.CATALOG).carga);
        long desde = Math.max(0, cat.indice - HISTORIAL_INICIAL);
        modelo.iniciar(cat, desde, corrida);
        while (!cerrada && modelo.ultimoIndice() < cat.indice) {
            Mensajes.Historia h = historia(c, modelo.ultimoIndice(), cat.indice - modelo.ultimoIndice());
            if (h.entradas.isEmpty()) break;
            for (Mensajes.Evento e : h.entradas) recibir(e);
        }
    }

    private void suscribir(Conexion c, Direccion d) throws IOException, ErrorRemoto, ModeloVigilante.Brecha {
        while (!cerrada) {
            c.enviar(Tipos.SUBSCRIBE, Mensajes.subscribe(++reqIds, modelo.ultimoIndice()));
            try {
                esperar(c, Tipos.SUBSCRIBE_OK);
                return;
            } catch (ErrorRemoto e) {
                if (e.codigo != ErrorRemoto.BRECHA_GRANDE) throw e;
            }
            // ERROR 13: ponerse al día por páginas de HISTORY_REQ y volver a pedir la suscripción.
            informar(new Estado(false, d, 0, modelo.corrida(), "",
                    "poniéndose al día desde el índice " + modelo.ultimoIndice() + "…"));
            Mensajes.Historia h = historia(c, modelo.ultimoIndice(), PAGINA);
            if (h.entradas.isEmpty()) throw new IOException("ERROR 13 y HISTORY_REQ no avanza");
            for (Mensajes.Evento e : h.entradas) recibir(e);
        }
    }

    private Mensajes.Historia historia(Conexion c, long despuesDe, long limite) throws IOException, ErrorRemoto {
        c.enviar(Tipos.HISTORY_REQ, Mensajes.historyReq(++reqIds, despuesDe, limite));
        return Mensajes.historyResp(esperar(c, Tipos.HISTORY_RESP).carga);
    }

    private static Trama esperar(Conexion c, int tipo) throws IOException, ErrorRemoto {
        while (true) {
            Trama t = c.leer();
            if (t.tipo == tipo) return t;
            if (t.tipo == Tipos.ERROR) throw Mensajes.error(t.carga).excepcion();
        }
    }

    private void recibir(Mensajes.Evento e) throws ModeloVigilante.Brecha {
        long antes = modelo.ultimoIndice();
        modelo.aplicar(e.indice, e.entrada);
        ultimoEventoNs = System.nanoTime();
        if (e.indice > antes) escucha.entrada(e.indice, e.entrada);
    }

    private void aprender(List<Direccion> anunciadas) {
        // Las direcciones escritas por el usuario mandan (el emulador, por ejemplo, no alcanza las anunciadas); lo
        // anunciado solo completa una lista incompleta.
        if (configuradas >= anunciadas.size()) return;
        List<Direccion> nuevas = new ArrayList<>();
        for (Direccion a : anunciadas) {
            boolean esta = false;
            for (Direccion d : candidatos) if (d.mismaRed(a)) esta = true;
            if (!esta) nuevas.add(a);
        }
        candidatos.addAll(nuevas);
    }

    private void informar(Estado e) {
        estado = e;
        escucha.estado(e);
    }

    // ------------------------------------------------------------------ hilos del reloj

    private void latir(Conexion c) {
        try {
            c.enviar(Tipos.PING, new byte[0]);
        } catch (IOException e) {
            c.close();
        }
    }

    /** Detecta una instancia que contesta pero se quedó atrás (aislada del consenso). */
    private void sondear() {
        try {
            Conexion mia = conexion;
            if (!suscrita || mia == null || candidatos.size() < 2) return;
            if (System.nanoTime() - ultimoEventoNs < plazos.sondeo * 1_000_000L) {
                marca = -1;
                return;
            }
            int n = candidatos.size();
            cursorSondeo = (cursorSondeo + 1) % n;
            if (cursorSondeo == actual % n) cursorSondeo = (cursorSondeo + 1) % n;
            int otro = cursorSondeo;
            Direccion d = candidatos.get(otro);
            try (Conexion s = Conexion.abrir(d.host, d.puertoClientes, plazos.conexion, plazos.conexion)) {
                s.enviar(Tipos.STATE_REQ, new byte[0]);
                s.enviar(Tipos.CLIENT_HELLO, Mensajes.clientHello(1, idCliente, Tipos.PAPEL_VIGILANTE));
                Mensajes.EstadoNodo nodo = Mensajes.stateResp(esperar(s, Tipos.STATE_RESP).carga);
                Mensajes.Bienvenida b = Mensajes.clientWelcome(esperar(s, Tipos.CLIENT_WELCOME).carga);
                if (!nodo.corrida.equals(modelo.corrida())) return;
                long anterior = marca;
                marca = b.indice;
                if (anterior >= 0 && suscrita && conexion == mia && modelo.ultimoIndice() < anterior) {
                    salto = otro;
                    motivoSalto = "la instancia conectada se quedó atrás; cambiando a " + d;
                    mia.close();
                }
            }
        } catch (IOException | ErrorRemoto | RuntimeException e) {
            // la sondeada no responde: se prueba otra la próxima vez
        }
    }
}
