package vigia.nucleo;

import java.io.IOException;

/** Una carga que no se puede decodificar exacta (truncada, con bytes de más o con UTF-8 inválido). */
public final class MalFormada extends IOException {
    private static final long serialVersionUID = 1L;

    public MalFormada(String motivo) {
        super(motivo);
    }
}
