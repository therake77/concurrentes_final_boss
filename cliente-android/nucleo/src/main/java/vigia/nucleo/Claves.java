package vigia.nucleo;

import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Claves de idempotencia de las entradas de este cliente (interfaces.md §2.1): {@code origen =
 * <idCliente>-<arranqueMs>} y {@code seq} desde 1, creciente. Se crea una por proceso; la usan los hilos de registros y
 * de alta ({@code AtomicLong}).
 */
public final class Claves {
    /**
     * Seq que se dejan libres detrás de un {@code ENROLL}: si el nodo tiene que repetir con «seq nuevo» (§2.5, paso 3),
     * no choca con la siguiente entrada de este cliente.
     */
    public static final int RESERVA_ALTA = 16;

    public final String idCliente;
    public final String origen;
    private final AtomicLong seq = new AtomicLong();

    public Claves(String idCliente, long arranqueMs) {
        this.idCliente = idCliente;
        this.origen = idCliente + "-" + arranqueMs;
    }

    public long siguiente() {
        return seq.incrementAndGet();
    }

    public long siguienteDeAlta() {
        return seq.getAndAdd(RESERVA_ALTA) + 1;
    }

    /** {@code and-<8 hex aleatorios>}: se genera una vez por instalación y se guarda. */
    public static String nuevoIdCliente() {
        return String.format("and-%08x", new SecureRandom().nextInt());
    }
}
