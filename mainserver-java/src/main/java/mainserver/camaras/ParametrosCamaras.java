package mainserver.camaras;

/**
 * Valores operativos del módulo de cámaras. Los valores por defecto son las PROPUESTAS de pendientes.md P-15
 * (muestreo 3 fps, cola corta), no valores decididos; por eso todo es configurable.
 *
 * @param fpsMuestreo          frames por segundo que pasan al pipeline (D-14: 2 a 5)
 * @param capacidadCola        frames en espera por cámara; al llenarse se descarta el más viejo
 * @param timeoutConexionMs    plazo para conectar
 * @param timeoutLecturaMs     plazo de cada lectura del socket (setSoTimeout)
 * @param esperaMinMs          primera espera antes de reconectar; se duplica en cada fallo
 * @param esperaMaxMs          tope de la espera creciente
 * @param plazoLectorMs        sin progreso del hilo lector durante este plazo, el vigilante lo reinicia
 * @param plazoProcesoMs       un frame procesándose más que este plazo hace que el vigilante reinicie el proceso
 * @param intervaloVigilanteMs cada cuánto revisa el vigilante
 * @param fallosFueraDeLinea   fallos de conexión seguidos para marcar la cámara fuera de línea
 * @param maxBytesFrame        tamaño máximo de un JPEG
 */
public record ParametrosCamaras(
    double fpsMuestreo,
    int capacidadCola,
    int timeoutConexionMs,
    int timeoutLecturaMs,
    int esperaMinMs,
    int esperaMaxMs,
    int plazoLectorMs,
    int plazoProcesoMs,
    int intervaloVigilanteMs,
    int fallosFueraDeLinea,
    int maxBytesFrame) {

  public ParametrosCamaras {
    if (!(fpsMuestreo > 0 && fpsMuestreo <= 60)) {
      throw new IllegalArgumentException("fpsMuestreo fuera de rango");
    }
    if (capacidadCola < 1 || timeoutConexionMs < 1 || timeoutLecturaMs < 1 || esperaMinMs < 1
        || esperaMaxMs < esperaMinMs || intervaloVigilanteMs < 1 || fallosFueraDeLinea < 1
        || maxBytesFrame < 1024 || plazoProcesoMs < 1) {
      throw new IllegalArgumentException("parámetros de cámaras inválidos");
    }
    // Un lector sano nunca pasa más de conexión + lectura (o la espera máxima) sin dar señales: el plazo del
    // vigilante tiene que ser mayor, o reiniciaría hilos sanos.
    if (plazoLectorMs <= (long) timeoutConexionMs + timeoutLecturaMs || plazoLectorMs <= esperaMaxMs) {
      throw new IllegalArgumentException(
          "plazoLectorMs debe superar timeoutConexionMs + timeoutLecturaMs y esperaMaxMs");
    }
  }

  public static ParametrosCamaras porDefecto() {
    return new ParametrosCamaras(3.0, 2, 3000, 5000, 500, 10_000, 20_000, 10_000, 1000, 3, 8 * 1024 * 1024);
  }
}
