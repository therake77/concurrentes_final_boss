package vigia.nucleo;

/** Plazos del cliente, en milisegundos. Las pruebas los acortan; no se cambian con la sesión en marcha. */
public final class Plazos {
    /** Para abrir un socket. */
    public int conexion = 2000;
    /** Para la respuesta a una petición. */
    public int respuesta = 6000;
    /** Cada cuánto el vigilante envía {@code PING}. */
    public int latido = 2000;
    /** Sin recibir nada en este tiempo, la instancia se da por muerta aunque no haya cerrado el socket. */
    public int silencio = 6000;
    /** Sin eventos en este tiempo, se pregunta a otra instancia hasta qué índice confirmó. */
    public int sondeo = 5000;
    /** Primera y mayor espera cuando ninguna instancia responde. */
    public int esperaMinima = 300;
    public int esperaMaxima = 3000;
    /** Respuesta de {@code ENROLL}: el nodo detecta y pide embeddings antes de contestar. */
    public int alta = 60000;
    /** Sin ninguna confirmación en este tiempo, un envío de registros se detiene y deja lo pendiente. */
    public int sinAvance = 20000;
}
