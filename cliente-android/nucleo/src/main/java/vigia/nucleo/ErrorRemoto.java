package vigia.nucleo;

/**
 * Una instancia respondió {@code ERROR} (códigos de interfaces.md §1.2).
 *
 * <p>Con {@code 99} y {@code 34} el código solo no basta: en el alta (§2.5) {@code MainServer} los usa para cosas
 * muy distintas y las distingue únicamente por el texto ({@code Altas.java}, {@code Applier.errorText}). Por eso
 * el mensaje de la excepción también mira el detalle que mandó el nodo.
 */
public final class ErrorRemoto extends Exception {
    private static final long serialVersionUID = 1L;

    public static final int MAL_FORMADA = 1;
    public static final int SIN_QUORUM = 5;
    public static final int BLOB_NO_ENCONTRADO = 10;
    public static final int NO_PERMITIDA = 12;
    public static final int BRECHA_GRANDE = 13;
    public static final int FOTO_SIN_ROSTRO = 20;
    public static final int FOTO_VARIOS_ROSTROS = 21;
    public static final int FOTO_ILEGIBLE = 22;
    public static final int SIN_IA = 23;
    public static final int CAMPO_INVALIDO = 31;
    public static final int VERSION_OBSOLETA = 34;
    public static final int INTERNO = 99;

    public final int codigo;
    /** El texto que mandó el nodo (en el 20 y el 21 dice qué foto). */
    public final String detalle;

    public ErrorRemoto(int codigo, String detalle) {
        super(mensaje(codigo, detalle));
        this.codigo = codigo;
        this.detalle = detalle;
    }

    private static String mensaje(int codigo, String detalle) {
        String claro = contextual(codigo, detalle);
        if (claro != null) return claro;
        return explicar(codigo) + (detalle.isEmpty() ? "" : " (" + detalle + ")");
    }

    /**
     * Explicación para el usuario de un {@code ERROR} del alta que depende del texto del nodo, o {@code null} si el
     * texto no es de los conocidos. Los textos son los de {@code Altas.alta} y {@code Altas.detectar}.
     */
    private static String contextual(int codigo, String detalle) {
        switch (codigo) {
            case INTERNO:
                if (detalle.startsWith("no hay modelo de detector")) {
                    return "El clúster todavía no tiene un modelo de detector de rostros activo, así que no puede"
                            + " agregar personas. Pide que activen uno y reintenta; las ocurrencias no se ven"
                            + " afectadas.";
                }
                if (detalle.startsWith("detector no disponible")) {
                    return "La instancia no pudo cargar el detector de rostros. Revisa la biblioteca y el modelo del"
                            + " servidor y reintenta (" + detalle + ").";
                }
                return null;
            case VERSION_OBSOLETA:
                if (detalle.startsWith("no hay modelo de embeddings")) {
                    return "El clúster todavía no tiene un modelo de reconocimiento (embeddings) activo, así que no puede"
                            + " agregar personas. Pide que activen uno y reintenta.";
                }
                if (detalle.contains("varias veces")) {
                    return "El modelo de reconocimiento cambió varias veces mientras se agregaba la persona. Vuelve"
                            + " a intentarlo.";
                }
                return null;
            case SIN_QUORUM:
                if (detalle.startsWith("no se pudo guardar el recorte")) {
                    return "Las instancias no consiguieron guardar el recorte del rostro (" + detalle
                            + "). Reintenta en un momento.";
                }
                return null;
            case CAMPO_INVALIDO:
                if (detalle.startsWith("el alta lleva de 3 a 10 fotos")) {
                    return "Para agregar una persona se necesitan entre 3 y 10 fotos.";
                }
                return null;
            default:
                return null;
        }
    }

    /** Explicación para el usuario según el código solo. */
    public static String explicar(int codigo) {
        switch (codigo) {
            case MAL_FORMADA: return "La instancia no entendió la petición.";
            case SIN_QUORUM: return "El clúster no tiene quórum o no conoce a su líder; reintenta en un momento.";
            case BLOB_NO_ENCONTRADO: return "La imagen no está en el almacén de ninguna instancia.";
            case NO_PERMITIDA: return "Los clientes no pueden enviar ese tipo de entrada.";
            case BRECHA_GRANDE: return "El cliente está demasiado atrasado para suscribirse.";
            case FOTO_SIN_ROSTRO: return "Una de las fotos no tiene ningún rostro. Reemplázala por una donde se vea la cara de frente.";
            case FOTO_VARIOS_ROSTROS: return "Una de las fotos tiene más de un rostro. Usa fotos donde salga solo esa persona.";
            case FOTO_ILEGIBLE: return "Una foto no se encontró en el almacén o no se pudo leer. Reintenta o reemplázala.";
            case SIN_IA: return "El subsistema de reconocimiento no está disponible. Intenta de nuevo en un momento.";
            case 30: return "Tipo de entrada desconocido.";
            case CAMPO_INVALIDO: return "Un campo no es válido.";
            case 32: return "Ya existe.";
            case 33: return "No existe.";
            case VERSION_OBSOLETA: return "El modelo cambió mientras se procesaba; vuelve a intentarlo.";
            case 35: return "La galería cambió mientras se procesaba; vuelve a intentarlo.";
            case INTERNO: return "Error interno de la instancia.";
            default: return "Error " + codigo + " de la instancia.";
        }
    }
}
