package consola.protocolo;

import java.io.IOException;

/** Trama o carga que no cumple interfaces.md. */
public class ProtocoloException extends IOException {
    private static final long serialVersionUID = 1L;

    public ProtocoloException(String msg) {
        super(msg);
    }
}
