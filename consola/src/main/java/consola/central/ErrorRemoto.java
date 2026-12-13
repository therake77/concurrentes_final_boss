package consola.central;

import java.io.IOException;

/** El agente respondió {@code ERROR} a una orden de la consola. */
public final class ErrorRemoto extends IOException {
    private static final long serialVersionUID = 1L;
    public final int codigo;

    public ErrorRemoto(int codigo, String mensaje) {
        super(mensaje + " (ERROR " + codigo + ")");
        this.codigo = codigo;
    }
}
