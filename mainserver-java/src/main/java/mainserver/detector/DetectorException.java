package mainserver.detector;

/** Error devuelto por {@code detectar} (interfaces.md §6.2): -1, -2 o -3. */
public final class DetectorException extends Exception {
  private static final long serialVersionUID = 1L;

  /** Código nativo: -1 argumentos inválidos, -2 handle inválido, -3 error interno. */
  public final int codigo;

  DetectorException(int codigo, String mensaje) {
    super(mensaje + " (código " + codigo + ")");
    this.codigo = codigo;
  }
}
