package vigia.nucleo;

/** Una instancia respondió {@code ERROR} (códigos de interfaces.md §1.2). */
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
    public static final int INTERNO = 99;

    public final int codigo;
    /** El texto que mandó el nodo (en el 20 y el 21 dice qué foto). */
    public final String detalle;

    public ErrorRemoto(int codigo, String detalle) {
        super(explicar(codigo) + (detalle.isEmpty() ? "" : " (" + detalle + ")"));
        this.codigo = codigo;
        this.detalle = detalle;
    }

    /** Explicación para el usuario. */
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
            case 31: return "Un campo no es válido.";
            case 32: return "Ya existe.";
            case 33: return "No existe.";
            case 34: return "El modelo cambió mientras se procesaba; vuelve a intentarlo.";
            case 35: return "La galería cambió mientras se procesaba; vuelve a intentarlo.";
            case INTERNO: return "Error interno de la instancia.";
            default: return "Error " + codigo + " de la instancia.";
        }
    }
}
