package vigia.nucleo;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Cliente de registros (D-16): envía {@code MANUAL_ENTRY} por {@code SUBMIT}, de a uno o en lote, con hasta
 * {@link #VENTANA} sin responder. Sigue los {@code REDIRECT} y, ante cualquier corte, repite <b>exactamente la misma
 * entrada</b> (mismo origen y seq), así que nunca duplica un registro.
 *
 * <p><b>Hilos:</b> no crea ninguno; {@link #enviar} bloquea y la llama un único hilo a la vez ({@code registros} en la
 * app). Sin candados.
 */
public final class ClienteRegistros {
    public static final int VENTANA = 32;
    /** Pausa antes de reintentar cuando no hay quórum o líder. */
    private static final int PAUSA_MS = 200;

    public enum Situacion { PENDIENTE, CONFIRMADO, RECHAZADO }

    /** Una entrada preparada: sus bytes no cambian en ningún reintento. */
    public static final class Registro {
        public final long seq;
        public final String texto;
        public final byte[] entrada;
        public volatile Situacion situacion = Situacion.PENDIENTE;
        public volatile long indice;
        public volatile String error;

        public Registro(long seq, String texto, byte[] entrada) {
            this.seq = seq;
            this.texto = texto;
            this.entrada = entrada;
        }
    }

    public interface Progreso {
        /** Cada vez que un registro queda confirmado o rechazado. */
        void resuelto(Registro r);

        /** Un corte, una redirección o falta de quórum. */
        default void aviso(String texto) {}
    }

    private final List<Direccion> instancias;
    private final Claves claves;
    private final Plazos plazos;
    private final Rutas rutas;
    private long reqIds;

    public ClienteRegistros(List<Direccion> instancias, Claves claves, Plazos plazos) {
        this.instancias = instancias;
        this.claves = claves;
        this.plazos = plazos;
        this.rutas = new Rutas(instancias);
    }

    /** @throws IllegalArgumentException si el texto no mide de 1 a 500 bytes en UTF-8 */
    public Registro preparar(String texto) {
        int n = Entradas.bytesUtf8(texto);
        if (n < 1 || n > Entradas.MAX_BYTES_TEXTO) {
            throw new IllegalArgumentException("El texto debe medir de 1 a 500 bytes (mide " + n + ").");
        }
        long seq = claves.siguiente();
        return new Registro(seq, texto, Entradas.manual(claves.origen, seq, texto));
    }

    /**
     * Envía los pendientes del lote y vuelve cuando todos se resolvieron, cuando pasa {@code plazos.sinAvance} sin
     * ninguna respuesta o cuando se cancela. Lo que quede {@code PENDIENTE} se puede volver a pasar tal cual.
     */
    public void enviar(List<Registro> lote, Progreso progreso, BooleanSupplier cancelado) {
        ArrayDeque<Registro> cola = new ArrayDeque<>();
        for (Registro r : lote) if (r.situacion == Situacion.PENDIENTE) cola.add(r);
        Map<Long, Registro> enVuelo = new LinkedHashMap<>();
        Conexion c = null;
        long avance = System.nanoTime();
        int fallos = 0;
        try {
            while ((!cola.isEmpty() || !enVuelo.isEmpty()) && !cancelado.getAsBoolean()) {
                if (System.nanoTime() - avance > plazos.sinAvance * 1_000_000L) {
                    progreso.aviso("El clúster no responde; quedan ocurrencias pendientes.");
                    break;
                }
                try {
                    if (c == null) {
                        devolver(cola, enVuelo);
                        Direccion d = rutas.actual();
                        c = Conexion.abrir(d.host, d.puertoClientes, plazos.conexion, plazos.respuesta);
                        c.enviar(Tipos.CLIENT_HELLO,
                                Mensajes.clientHello(++reqIds, claves.idCliente, Tipos.PAPEL_REGISTROS));
                    }
                    while (enVuelo.size() < VENTANA && !cola.isEmpty()) {
                        Registro r = cola.pollFirst();
                        long id = ++reqIds;
                        enVuelo.put(id, r);
                        c.enviar(Tipos.SUBMIT, Mensajes.submit(id, r.entrada));
                    }
                    Trama t = c.leer();
                    if (t.tipo == Tipos.SUBMIT_OK) {
                        Mensajes.Indice ok = Mensajes.indice(t.carga);
                        Registro r = enVuelo.remove(ok.reqId);
                        if (r != null) {
                            r.indice = ok.indice;
                            r.situacion = Situacion.CONFIRMADO;
                            avance = System.nanoTime();
                            fallos = 0;
                            progreso.resuelto(r);
                        }
                    } else if (t.tipo == Tipos.ERROR) {
                        Mensajes.Fallo f = Mensajes.error(t.carga);
                        Registro r = enVuelo.get(f.reqId);
                        if (r == null) continue;
                        if (f.codigo == ErrorRemoto.SIN_QUORUM) {
                            progreso.aviso(ErrorRemoto.explicar(f.codigo));
                            c.close();
                            c = null;
                            rutas.siguiente();
                            pausar(PAUSA_MS);
                        } else {
                            enVuelo.remove(f.reqId);
                            r.error = ErrorRemoto.explicar(f.codigo);
                            r.situacion = Situacion.RECHAZADO;
                            avance = System.nanoTime();
                            progreso.resuelto(r);
                        }
                    } else if (t.tipo == Tipos.REDIRECT) {
                        Mensajes.Redireccion destino = Mensajes.redirect(t.carga);
                        progreso.aviso("Redirigido a la instancia " + destino.idNodo + ".");
                        rutas.redirigir(destino);
                        c.close();
                        c = null;
                        // Si dos instancias se redirigen entre sí (cambio de líder), no girar en vacío.
                        if (++fallos > instancias.size()) pausar(PAUSA_MS);
                    } else if (t.tipo == Tipos.PING) {
                        c.enviar(Tipos.PONG, t.carga);
                    }
                } catch (IOException e) {
                    progreso.aviso("Sin respuesta de " + rutas.actual() + "; probando otra instancia.");
                    if (c != null) c.close();
                    c = null;
                    rutas.siguiente();
                    if (++fallos >= instancias.size()) pausar(plazos.esperaMinima);
                }
            }
        } finally {
            if (c != null) c.close();
        }
    }

    /** Lo que iba sin respuesta vuelve al principio de la cola, en su orden. */
    private static void devolver(ArrayDeque<Registro> cola, Map<Long, Registro> enVuelo) {
        ArrayDeque<Registro> antes = new ArrayDeque<>(enVuelo.values());
        enVuelo.clear();
        for (Iterator<Registro> it = antes.descendingIterator(); it.hasNext(); ) cola.addFirst(it.next());
    }

    private static void pausar(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
