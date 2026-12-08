package mainserver.camaras;

/**
 * Siguiente etapa del pipeline (detector → embeddings → galería → filtro temporal → propuesta de DETECTION).
 *
 * <p>Esa etapa depende de contratos aún no congelados (interfaces.md §2, §4 y §5, P-6), así que el módulo de
 * cámaras solo entrega frames ya decodificados y no sabe qué se hace con ellos.
 *
 * <p>Se llama desde el hilo de proceso de cada cámara: hay un hilo por cámara, así que una implementación que
 * comparta estado entre cámaras debe protegerlo. Si la llamada se atasca, el vigilante abandona ese hilo y
 * arranca otro (D-26); el hilo abandonado no vuelve a llamar.
 */
@FunctionalInterface
public interface DestinoFrames {
  void recibir(int camara, long horaMs, ImagenGris imagen, byte[] jpeg) throws Exception;
}
