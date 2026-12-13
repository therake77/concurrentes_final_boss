package mainserver.detector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import mainserver.camaras.ImagenGris;

/**
 * Un handle del detector en Rust (interfaces.md §6) con sus búferes de salida, reutilizados entre llamadas.
 *
 * <p>Antes de crear el primero hay que cargar la biblioteca con {@link DetectorNativo#cargar}.
 *
 * <p><b>Hilos y candados:</b> no crea hilos en Java (la biblioteca usa los suyos dentro de cada llamada; se fijan
 * con la variable de entorno {@code DETECTOR_HILOS}). <b>No es seguro entre hilos</b> y no tiene candados: §6 pide
 * que un handle no se use desde dos hilos a la vez, así que cada hilo de proceso de cámara crea el suyo. Tampoco se
 * debe cerrar desde otro hilo mientras se está usando.
 */
public final class Detector implements AutoCloseable {
  /** Lados máximos del frame que acepta la biblioteca (§6.3): lado mayor ≤ 1920 y lado menor ≤ 1080. */
  public static final int LADO_MAYOR_MAX = 1920;

  public static final int LADO_MENOR_MAX = 1080;

  private final int maxCajas;
  private final int[] cajas;
  private final float[] puntuaciones;
  private final byte[] recortes;
  private long handle;

  /**
   * @param pesos CUBW v2 de detector (§7)
   * @param maxCajas máximo de caras por frame; las de menor puntuación se descartan
   * @throws IllegalArgumentException si los pesos no son válidos o {@code maxCajas < 0}
   */
  public Detector(byte[] pesos, int maxCajas) {
    if (maxCajas < 0 || maxCajas > (Integer.MAX_VALUE / Deteccion.BYTES_RECORTE)) {
      throw new IllegalArgumentException("maxCajas fuera de rango: " + maxCajas);
    }
    if (pesos == null) {
      throw new IllegalArgumentException("faltan los pesos del detector");
    }
    long h = DetectorNativo.crear(pesos);
    if (h == 0) {
      throw new IllegalArgumentException("los pesos no son un CUBW v2 de detector válido");
    }
    this.handle = h;
    this.maxCajas = maxCajas;
    this.cajas = new int[4 * maxCajas];
    this.puntuaciones = new float[maxCajas];
    this.recortes = new byte[Deteccion.BYTES_RECORTE * maxCajas];
  }

  public int maxCajas() {
    return maxCajas;
  }

  /**
   * Detecta las caras del frame.
   *
   * @param umbral puntuación mínima (D-35: 0,85–0,9)
   * @return las cajas ordenadas por puntuación descendente, con su recorte (copias propias)
   * @throws DetectorException si la biblioteca devuelve un código de error
   * @throws IllegalStateException si el detector ya se cerró
   */
  public List<Deteccion> detectar(ImagenGris imagen, float umbral) throws DetectorException {
    if (handle == 0) {
      throw new IllegalStateException("el detector está cerrado");
    }
    int n = DetectorNativo.detectar(
        handle, imagen.pixeles(), imagen.ancho(), imagen.alto(), umbral, cajas, puntuaciones, recortes);
    if (n < 0) {
      throw new DetectorException(n, motivo(n, imagen, umbral));
    }
    if (n == 0) {
      return Collections.emptyList();
    }
    List<Deteccion> salida = new ArrayList<>(n);
    for (int i = 0; i < n; i++) {
      int base = Deteccion.BYTES_RECORTE * i;
      salida.add(new Deteccion(cajas[4 * i], cajas[4 * i + 1], cajas[4 * i + 2], cajas[4 * i + 3], puntuaciones[i],
          Arrays.copyOfRange(recortes, base, base + Deteccion.BYTES_RECORTE)));
    }
    return salida;
  }

  private static String motivo(int codigo, ImagenGris imagen, float umbral) {
    switch (codigo) {
      case -1:
        int mayor = Math.max(imagen.ancho(), imagen.alto());
        int menor = Math.min(imagen.ancho(), imagen.alto());
        if (mayor > LADO_MAYOR_MAX || menor > LADO_MENOR_MAX) {
          return "frame de " + imagen.ancho() + "x" + imagen.alto() + " fuera del límite del detector ("
              + LADO_MAYOR_MAX + "x" + LADO_MENOR_MAX + ")";
        }
        if (Float.isNaN(umbral)) {
          return "umbral NaN";
        }
        return "argumentos inválidos para el detector (frame " + imagen.ancho() + "x" + imagen.alto() + ")";
      case -2:
        return "handle del detector inválido";
      case -3:
        return "error interno del detector";
      default:
        return "código desconocido del detector";
    }
  }

  /** Libera el handle. Se puede llamar más de una vez. */
  @Override
  public void close() {
    long h = handle;
    handle = 0;
    if (h != 0) {
      DetectorNativo.destruir(h);
    }
  }
}
