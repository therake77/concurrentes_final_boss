package mainserver.camaras;

/** Foto del estado de una cámara para monitores y consola (solo lectura). */
public record EstadoCamara(
    int camara,
    String url,
    Conexion conexion,
    long framesLeidos,
    long framesAceptados,
    long framesProcesados,
    long framesDescartados,
    long erroresProceso,
    long reconexiones,
    long reiniciosVigilante,
    long msDesdeUltimoFrame,
    String ultimoError) {

  /** "La cámara no responde" (FUERA_DE_LINEA) es distinto de "mi módulo falló" (D-26). */
  public enum Conexion { CONECTANDO, EN_LINEA, FUERA_DE_LINEA, DETENIDA }
}
