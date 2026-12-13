package mainserver.consensus;

/**
 * Receptor de entradas confirmadas. El motor lo invoca en orden estricto de índice
 * y desde un único hilo; la máquina de estados del chat lo implementa.
 */
@FunctionalInterface
public interface CommitListener {
    /** @param index índice del log, empieza en 1 y crece de a uno sin huecos */
    void onCommit(long index, byte[] entry);
}
