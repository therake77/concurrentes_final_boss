package mainserver.node;

import java.util.List;
import mainserver.wire.Sobre;

/**
 * Máquina de estados de {@code MainServer}: aplica las entradas confirmadas en orden y de forma determinista.
 *
 * <p>Las reglas de cada entrada ({@code DETECTION}, {@code PERSON_ADD}, {@code MODEL_ACTIVE}, …) van en
 * {@code maquina-estados.md}, que todavía no existe (interfaces.md §4 es borrador, P-6 abierto). Por eso el núcleo
 * depende solo de esta interfaz y la implementación actual es {@link RegistroOpaco}.
 *
 * <p><b>Concurrencia:</b> la aplica un solo hilo (el aplicador). Las implementaciones protegen su estado con el
 * monitor de la instancia ({@code synchronized}); el aplicador y el puerto de clientes toman ese mismo monitor para
 * leer de forma consistente con lo que se envía a los clientes.
 */
public interface StateMachine {
    int OK = 0;
    int BAD_REQUEST = 1;
    int INTERNAL = 0xFFFE;
    int DUPLICATE = 0xFFFF;

    /** Resultado de aplicar una entrada. */
    record Applied(long index, int result, Sobre sobre, long originalIndex, int originalResult,
            List<String> nuevosBlobs) {}

    /** Aplica la entrada del índice {@code index}, que debe ser {@code últimoÍndice + 1}. */
    Applied apply(long index, byte[] entrada);

    long lastIndex();

    /** Último índice aplicado y hash del historial, leídos juntos: {@code {Long, byte[]}}. */
    Object[] progress();

    /** Entrada tal como la ven los clientes, índice desde 1. */
    byte[] clientView(long index);

    /** Entrada original del log, índice desde 1. */
    byte[] originalEntry(long index);

    /** {@code true} si el log referencia el blob (en hex): el almacén no lo borra como huérfano. */
    boolean hasChunk(String chunkHex);

    /** Blobs referenciados por el log (en hex): el almacén trae los que le falten. */
    List<String> chunkIds();

    /** Hash del estado en forma canónica. */
    byte[] stateHash();
}
