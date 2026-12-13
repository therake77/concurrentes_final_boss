package consola.central;

import consola.protocolo.EstadoNodo;
import consola.protocolo.Trama;
import consola.protocolo.Tramas;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Consulta {@code STATE_REQ} al puerto de clientes de los MainServer (interfaces.md §1.2: vale en cualquier
 * puerto, sin sesión). Una conexión corta por consulta; las de varios nodos van en paralelo para que un nodo caído
 * (que tarda en dar timeout) no retrase la lectura de los demás.
 *
 * <p>Hilos: un pool de hilos demonio {@code sondeo-N}; no hay estado compartido.
 */
public final class SondeoNodos implements AutoCloseable {
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "sondeo");
        t.setDaemon(true);
        return t;
    });
    private final int conexionMs, lecturaMs;

    public SondeoNodos(int conexionMs, int lecturaMs) {
        this.conexionMs = conexionMs;
        this.lecturaMs = lecturaMs;
    }

    /** El estado de un nodo, o {@code null} si no responde. */
    public EstadoNodo consultar(String host, int puerto) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, puerto), conexionMs);
            s.setSoTimeout(lecturaMs);
            Tramas t = new Tramas(s.getInputStream(), s.getOutputStream());
            t.escribir(EstadoNodo.TIPO_STATE_REQ, new byte[0]);
            Trama f;
            do {
                f = t.leer(); // un nodo puede empujar EVENT antes; aquí no hay suscripción, pero se tolera
            } while (f.tipo() != EstadoNodo.TIPO_STATE_RESP);
            return EstadoNodo.decodificar(f.carga());
        } catch (IOException e) {
            return null;
        }
    }

    /** Consulta en paralelo a todos los nodos: id → estado (o {@code null}). */
    public Map<Integer, EstadoNodo> consultarTodos(List<Despliegue.Nodo> nodos) {
        Map<Integer, Future<EstadoNodo>> fs = new TreeMap<>();
        for (Despliegue.Nodo n : nodos) fs.put(n.id(), pool.submit(() -> consultar(n.host(), n.puertoClientes())));
        Map<Integer, EstadoNodo> out = new TreeMap<>();
        for (Map.Entry<Integer, Future<EstadoNodo>> e : fs.entrySet()) {
            try {
                out.put(e.getKey(), e.getValue().get(conexionMs + lecturaMs + 500L, TimeUnit.MILLISECONDS));
            } catch (Exception ex) {
                out.put(e.getKey(), null);
            }
        }
        return out;
    }

    public List<EstadoNodo> vivos(Map<Integer, EstadoNodo> todos) {
        List<EstadoNodo> v = new ArrayList<>();
        for (EstadoNodo e : todos.values()) if (e != null) v.add(e);
        return v;
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
