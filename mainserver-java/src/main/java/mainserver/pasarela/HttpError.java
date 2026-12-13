package mainserver.pasarela;

/** Error HTTP con su código; el mensaje es la línea de texto del cuerpo. */
final class HttpError extends Exception {
    private static final long serialVersionUID = 1L;
    final int code;

    HttpError(int code, String message) {
        super(message, null, false, false);
        this.code = code;
    }
}
