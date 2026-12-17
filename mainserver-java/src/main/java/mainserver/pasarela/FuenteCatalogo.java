package mainserver.pasarela;

import java.io.IOException;
import java.util.Map;

/**
 * De dónde saca la pasarela las cámaras que puede mostrar. La URL de cada cámara sale solo del catálogo replicado
 * (interfaces.md §2.3), nunca del navegador: si no, la pasarela sería un proxy abierto. La implementación real es
 * {@link CatalogoNodos}; las pruebas usan una falsa.
 */
interface FuenteCatalogo {
    /** Cámaras del catálogo: número de cámara → URL. Lanza {@link IOException} si no se pudo obtener. */
    Map<Integer, String> camaras() throws IOException;
}
