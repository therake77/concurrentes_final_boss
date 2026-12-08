package vigia.nucleo;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Descarga los frames por su SHA-256 con una caché en memoria acotada en bytes. Atiende primero lo pedido último (lo
 * que está en pantalla) y descarta lo más viejo si la cola se llena, así una ráfaga de detecciones no acumula
 * trabajo sin límite. Un mismo frame pedido por varias filas se descarga una sola vez.
 *
 * <p><b>Hilos:</b> {@code frames-N}, cada uno con su {@link CanalArchivos}; los {@link Receptor} se llaman en esos
 * hilos o, si la respuesta ya se sabe, en el que pide. <b>Candado:</b> el monitor de la instancia protege la caché, la
 * cola, los pedidos y los fallos; no se toma durante la descarga ni al avisar a los receptores.
 */
public final class CargadorFrames implements AutoCloseable {
    /** Tras un fallo, no se vuelve a pedir ese frame durante este tiempo. */
    private static final long ESPERA_TRAS_FALLO_NS = 3_000_000_000L;
    private static final int MAX_FALLOS_RECORDADOS = 256;

    public interface Receptor {
        /** {@code datos} es el JPEG, o {@code null} y entonces {@code error} dice por qué. */
        void recibido(byte[] datos, String error);
    }

    private final long maxBytes;
    private final int maxPendientes;
    private final List<Direccion> instancias;
    private final AtomicInteger preferida = new AtomicInteger();
    private final LinkedHashMap<String, byte[]> cache = new LinkedHashMap<>(64, 0.75f, true);
    private long bytesEnCache;
    private final ArrayDeque<String> cola = new ArrayDeque<>(); // al frente, lo pedido último
    private final Map<String, Pedido> pedidos = new HashMap<>(); // en cola o descargándose
    private final LinkedHashMap<String, Long> fallos = new LinkedHashMap<>();
    private final List<Thread> hilos = new ArrayList<>();
    private boolean cerrado;

    private static final class Pedido {
        final byte[] sha;
        final List<Receptor> receptores = new ArrayList<>();

        Pedido(byte[] sha) {
            this.sha = sha;
        }
    }

    public CargadorFrames(List<Direccion> instancias, Plazos plazos, int numeroHilos, long maxBytes,
            int maxPendientes) {
        this.instancias = instancias;
        this.maxBytes = maxBytes;
        this.maxPendientes = maxPendientes;
        for (int i = 0; i < numeroHilos; i++) {
            CanalArchivos canal = new CanalArchivos(instancias, plazos, preferida);
            Thread t = new Thread(() -> trabajar(canal), "frames-" + i);
            t.setDaemon(true);
            hilos.add(t);
            t.start();
        }
    }

    /** Descargar de la instancia a la que está conectado el vigilante: la que se sabe que responde. */
    public void preferir(Direccion d) {
        for (int i = 0; i < instancias.size(); i++) {
            if (instancias.get(i).mismaRed(d)) preferida.set(i);
        }
    }

    public synchronized byte[] enCache(byte[] sha) {
        return cache.get(Hashes.hex(sha));
    }

    public void pedir(byte[] sha, Receptor r) {
        String clave = Hashes.hex(sha);
        byte[] datos;
        String error = null;
        List<Receptor> descartados = new ArrayList<>();
        synchronized (this) {
            datos = cache.get(clave);
            if (datos == null) {
                Long hasta = fallos.get(clave);
                if (cerrado) {
                    error = "cerrado";
                } else if (hasta != null && System.nanoTime() < hasta) {
                    error = "no se pudo descargar hace un momento";
                } else {
                    Pedido p = pedidos.get(clave);
                    if (p == null) {
                        p = new Pedido(sha);
                        pedidos.put(clave, p);
                        cola.addFirst(clave);
                    } else if (cola.remove(clave)) {
                        cola.addFirst(clave);
                    }
                    p.receptores.add(r);
                    while (cola.size() > maxPendientes) {
                        Pedido viejo = pedidos.remove(cola.pollLast());
                        descartados.addAll(viejo.receptores);
                    }
                    notifyAll();
                }
            }
        }
        if (datos != null || error != null) r.recibido(datos, error);
        for (Receptor d : descartados) d.recibido(null, "descartado");
    }

    public synchronized long bytesEnCache() {
        return bytesEnCache;
    }

    public synchronized int pendientes() {
        return cola.size();
    }

    private void trabajar(CanalArchivos canal) {
        try (CanalArchivos c = canal) {
            while (true) {
                String clave;
                Pedido p;
                synchronized (this) {
                    while (!cerrado && cola.isEmpty()) wait();
                    if (cerrado) return;
                    clave = cola.pollFirst();
                    p = pedidos.get(clave);
                }
                byte[] datos = null;
                String error = null;
                try {
                    datos = c.bajar(p.sha);
                } catch (IOException | ErrorRemoto | RuntimeException e) {
                    error = e.getMessage();
                }
                List<Receptor> avisar;
                synchronized (this) {
                    pedidos.remove(clave);
                    avisar = new ArrayList<>(p.receptores);
                    if (datos != null) guardar(clave, datos);
                    else recordarFallo(clave);
                }
                for (Receptor r : avisar) r.recibido(datos, error);
            }
        } catch (InterruptedException e) {
            // cerrando
        }
    }

    private void guardar(String clave, byte[] datos) {
        fallos.remove(clave);
        byte[] antes = cache.put(clave, datos);
        bytesEnCache += datos.length - (antes == null ? 0 : antes.length);
        Iterator<byte[]> it = cache.values().iterator();
        while (bytesEnCache > maxBytes && cache.size() > 1 && it.hasNext()) {
            bytesEnCache -= it.next().length;
            it.remove();
        }
    }

    private void recordarFallo(String clave) {
        fallos.remove(clave);
        fallos.put(clave, System.nanoTime() + ESPERA_TRAS_FALLO_NS);
        Iterator<String> it = fallos.keySet().iterator();
        while (fallos.size() > MAX_FALLOS_RECORDADOS && it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            cerrado = true;
            cola.clear();
            pedidos.clear();
            cache.clear();
            bytesEnCache = 0;
            notifyAll();
        }
        for (Thread t : hilos) t.interrupt();
    }
}
