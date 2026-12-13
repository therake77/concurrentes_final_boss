package mainserver.detector;

import java.nio.file.Paths;

/**
 * Funciones nativas del detector en Rust (interfaces.md §6.2). La firma de los tres métodos {@code native} es parte
 * del contrato: Rust exporta {@code Java_mainserver_detector_DetectorNativo_crear}, {@code …_destruir} y
 * {@code …_detectar}, así que no se renombran ni se cambian de paquete.
 *
 * <p>El resto de {@code mainserver} usa {@link Detector}, que envuelve un handle y traduce los códigos de error.
 *
 * <p><b>Hilos y candados:</b> no crea hilos. {@link #cargar} es {@code synchronized} sobre la clase para que la
 * biblioteca se cargue una sola vez aunque varios hilos de cámara arranquen a la vez; protege {@link #cargada}.
 * Las funciones nativas no tienen estado global (§6): un handle no se usa desde dos hilos a la vez.
 */
public final class DetectorNativo {
  private DetectorNativo() {}

  /** Ruta de la biblioteca cargada, o {@code null} si aún no se cargó. Protegida por el candado de la clase. */
  private static String cargada;

  /** Devuelve el handle, o 0 si los pesos no son un CUBW v2 de detector válido. */
  static native long crear(byte[] pesos);

  static native void destruir(long h);

  /**
   * Devuelve {@code n ≥ 0} cajas ordenadas por puntuación descendente; -1 argumentos inválidos, -2 handle
   * inválido, -3 error interno. {@code max = puntuaciones.length}.
   */
  static native int detectar(
      long h,
      byte[] gris,
      int ancho,
      int alto,
      float umbral,
      int[] cajas, // 4 × max: x, y, ancho, alto
      float[] puntuaciones, // max
      byte[] recortes); // max × 4096

  /**
   * Carga la biblioteca una sola vez. Con {@code ruta} (clave {@code detector.lib} de la configuración) usa
   * {@code System.load}; sin ella, {@code System.loadLibrary("detector")}, que la busca en
   * {@code java.library.path}. Las llamadas siguientes no hacen nada.
   *
   * @throws UnsatisfiedLinkError si la biblioteca no se encuentra o no es la del detector
   */
  public static synchronized void cargar(String ruta) {
    if (cargada != null) {
      return;
    }
    if (ruta != null && !ruta.isBlank()) {
      String absoluta = Paths.get(ruta.trim()).toAbsolutePath().normalize().toString();
      System.load(absoluta);
      cargada = absoluta;
    } else {
      System.loadLibrary("detector");
      cargada = System.mapLibraryName("detector") + " (java.library.path)";
    }
    // La biblioteca lee DETECTOR_HILOS al crear cada handle; Java no puede cambiarla una vez arrancado.
    String hilos = System.getenv("DETECTOR_HILOS");
    if (hilos == null) {
      System.out.println("detector: cargado " + cargada + "; DETECTOR_HILOS no está definido: cada llamada usa"
          + " hasta 4 hilos (con varias cámaras conviene 1; ver correr.sh)");
    } else {
      System.out.println("detector: cargado " + cargada + "; DETECTOR_HILOS=" + hilos);
    }
  }

  /** {@code true} si {@link #cargar} ya cargó la biblioteca. */
  public static synchronized boolean cargada() {
    return cargada != null;
  }
}
