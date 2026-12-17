package mainserver.pasarela;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Caché del catálogo de cámaras sobre una {@link FuenteCatalogo}: se vuelve a pedir cuando tiene más de
 * {@code ttlMs}; {@code forzar} lo pide antes (un id desconocido), pero no más de una vez cada {@code forzadoMs},
 * para que un navegador que pide ids inexistentes no inunde a los nodos. Si una consulta falla se sigue usando la
 * última copia buena; sin ninguna, lanza {@link IOException} con el motivo.
 *
 * <p><b>Hilos:</b> ninguno propio. <b>Candados:</b> {@code refresco} serializa las consultas a la fuente (una a la
 * vez; los demás esperan su resultado) y protege el paso a una copia nueva; {@code copia} es {@code volatile} e
 * inmutable, así que leer una copia vigente no toma el candado.
 */
final class CatalogoCamaras {
    private record Copia(Map<Integer, String> camaras, long intentoNs, String fallo) {}

    private final FuenteCatalogo fuente;
    private final long ttlNs;
    private final long forzadoNs;
    private final ReentrantLock refresco = new ReentrantLock();
    private volatile Copia copia; // null antes del primer intento

    CatalogoCamaras(FuenteCatalogo fuente, int ttlMs, int forzadoMs) {
        this.fuente = fuente;
        this.ttlNs = ttlMs * 1_000_000L;
        this.forzadoNs = forzadoMs * 1_000_000L;
    }

    Map<Integer, String> camaras(boolean forzar) throws IOException {
        Copia c = copia;
        if (!toca(c, forzar)) return resultado(c);
        refresco.lock();
        try {
            c = copia;
            if (toca(c, forzar)) {
                Map<Integer, String> m = null;
                String fallo = null;
                try {
                    m = Map.copyOf(fuente.camaras());
                } catch (IOException | RuntimeException e) {
                    fallo = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                c = new Copia(m != null ? m : (c == null ? null : c.camaras()), System.nanoTime(), fallo);
                copia = c;
            }
            return resultado(c);
        } finally {
            refresco.unlock();
        }
    }

    private boolean toca(Copia c, boolean forzar) {
        if (c == null) return true;
        long edad = System.nanoTime() - c.intentoNs();
        return edad >= ttlNs || (forzar && edad >= forzadoNs);
    }

    private static Map<Integer, String> resultado(Copia c) throws IOException {
        if (c.camaras() == null) throw new IOException(c.fallo());
        return c.camaras();
    }
}
