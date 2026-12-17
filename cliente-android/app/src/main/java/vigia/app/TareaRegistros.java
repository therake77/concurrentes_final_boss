package vigia.app;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import vigia.nucleo.ClienteRegistros;
import vigia.nucleo.Direccion;

/**
 * El envío de ocurrencias ({@code MANUAL_ENTRY}) en segundo plano y lo que la pantalla muestra de él.
 *
 * <p><b>Hilos:</b> uno, {@code registros}. <b>Candado:</b> el monitor de la instancia protege contadores, líneas y el
 * lote; no se toma mientras se espera a la red.
 */
final class TareaRegistros {
    private static final int MAX_LINEAS = 60;
    /** Caracteres del texto que se muestran en cada línea del historial. */
    private static final int MAX_TEXTO = 60;

    private final AplicacionVigia app;
    private final ExecutorService hilo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "registros");
        t.setDaemon(true);
        return t;
    });
    private final ArrayDeque<String> lineas = new ArrayDeque<>();
    private ClienteRegistros cliente;
    private List<Direccion> direcciones;
    private List<ClienteRegistros.Registro> lote = new ArrayList<>();
    private boolean ocupada;
    private volatile boolean cancelar;
    private int total;
    private int confirmados;
    private int rechazados;
    private long inicio;
    private long fin;
    private String aviso = "";
    private long cambios;

    TareaRegistros(AplicacionVigia app) {
        this.app = app;
    }

    /** Hilo de la interfaz. Los textos ya vienen validados (1 a 500 bytes). */
    synchronized void enviar(List<String> textos) {
        if (ocupada) return;
        ClienteRegistros c = cliente();
        List<ClienteRegistros.Registro> nuevo = new ArrayList<>(textos.size());
        for (String t : textos) nuevo.add(c.preparar(t));
        arrancar(c, nuevo);
    }

    /** Vuelve a enviar, idénticos, los que quedaron sin respuesta. */
    synchronized void reintentar() {
        if (ocupada) return;
        List<ClienteRegistros.Registro> pendientes = new ArrayList<>();
        for (ClienteRegistros.Registro r : lote) {
            if (r.situacion == ClienteRegistros.Situacion.PENDIENTE) pendientes.add(r);
        }
        if (!pendientes.isEmpty()) arrancar(cliente(), pendientes);
    }

    void cancelar() {
        cancelar = true;
    }

    private ClienteRegistros cliente() {
        if (cliente == null || direcciones != app.instancias()) {
            direcciones = app.instancias();
            cliente = new ClienteRegistros(direcciones, app.claves, app.plazos);
        }
        return cliente;
    }

    private void arrancar(ClienteRegistros c, List<ClienteRegistros.Registro> nuevo) {
        lote = nuevo;
        total = nuevo.size();
        confirmados = rechazados = 0;
        ocupada = true;
        cancelar = false;
        aviso = "";
        inicio = System.nanoTime();
        cambios++;
        hilo.execute(() -> {
            try {
                c.enviar(nuevo, new ClienteRegistros.Progreso() {
                    @Override
                    public void resuelto(ClienteRegistros.Registro r) {
                        anotar(r);
                    }

                    @Override
                    public void aviso(String texto) {
                        avisar(texto);
                    }
                }, () -> cancelar);
            } catch (RuntimeException e) {
                avisar("Error: " + e.getMessage());
            } finally {
                terminar();
            }
        });
    }

    private synchronized void anotar(ClienteRegistros.Registro r) {
        if (r.situacion == ClienteRegistros.Situacion.CONFIRMADO) {
            confirmados++;
            linea("índice " + r.indice + " · " + corto(r.texto) + " · confirmada");
        } else {
            rechazados++;
            linea("sin índice · " + corto(r.texto) + " · rechazada: " + r.error);
        }
        aviso = "";
        cambios++;
    }

    private synchronized void avisar(String texto) {
        aviso = texto;
        cambios++;
    }

    private synchronized void terminar() {
        ocupada = false;
        fin = System.nanoTime();
        cambios++;
    }

    private void linea(String l) {
        lineas.addFirst(l);
        while (lineas.size() > MAX_LINEAS) lineas.removeLast();
    }

    /** El texto en una línea y recortado, para que «confirmada» o «rechazada» quede a la vista. */
    private static String corto(String t) {
        String s = t.replace('\r', ' ').replace('\n', ' ');
        if (s.length() <= MAX_TEXTO) return s;
        int n = Character.isHighSurrogate(s.charAt(MAX_TEXTO - 1)) ? MAX_TEXTO - 1 : MAX_TEXTO;
        return s.substring(0, n) + "…";
    }

    synchronized long cambios() {
        return cambios;
    }

    synchronized boolean ocupada() {
        return ocupada;
    }

    synchronized int pendientes() {
        return total - confirmados - rechazados;
    }

    /** Ocurrencias del último envío (para la barra de progreso). */
    synchronized int total() {
        return total;
    }

    /** Confirmadas más rechazadas del último envío. */
    synchronized int resueltos() {
        return confirmados + rechazados;
    }

    /** Una línea: confirmadas, rechazadas, tiempo y ritmo. Vacía si aún no se envió nada. */
    synchronized String resumen() {
        if (total == 0) return "";
        double s = ((ocupada ? System.nanoTime() : fin) - inicio) / 1e9;
        String r = String.format(Locale.getDefault(), "%d de %d confirmadas · %d rechazadas · %.1f s", confirmados, total,
                rechazados, s);
        if (confirmados > 1 && s > 0) r += String.format(Locale.getDefault(), " · %.0f por segundo", confirmados / s);
        return r;
    }

    /** Lo que quedó sin confirmar y el último aviso del envío; vacío si no hay nada que decir. */
    synchronized String nota() {
        String r = !ocupada && pendientes() > 0 ? "Quedaron " + pendientes() + " sin confirmar." : "";
        if (!aviso.isEmpty()) r += (r.isEmpty() ? "" : "\n") + aviso;
        return r;
    }

    /** Historial, de la más reciente a la más vieja: «índice N · texto · confirmada» o «… · rechazada: motivo». */
    synchronized List<String> historial() {
        return new ArrayList<>(lineas);
    }
}
