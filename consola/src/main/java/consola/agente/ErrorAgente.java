package consola.agente;

/** Un comando que el agente rechaza o que falla; el código viaja en {@code ERROR} (ver {@code Mensaje.Error}). */
public final class ErrorAgente extends Exception {
    private static final long serialVersionUID = 1L;
    public final int codigo;

    public ErrorAgente(int codigo, String mensaje) {
        super(mensaje);
        this.codigo = codigo;
    }
}
