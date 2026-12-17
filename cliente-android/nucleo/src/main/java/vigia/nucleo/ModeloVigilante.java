package vigia.nucleo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Estado del vigilante: las filas recientes (acotadas) y los nombres de personas y cámaras. Se alimenta con las
 * entradas del log en orden y sin huecos, así que nunca pierde ni repite una fila.
 *
 * <p><b>Candado:</b> el monitor de la instancia protege todo. Escribe el hilo de la sesión; la interfaz lee copias con
 * {@link #filas()}.
 */
public final class ModeloVigilante {
    /** Filas que se conservan; las más antiguas se descartan para que la tabla no crezca sin límite. */
    public static final int MAX_FILAS = 2000;

    /** Falta al menos un índice entre el último aplicado y el que llegó. */
    public static final class Brecha extends Exception {
        private static final long serialVersionUID = 1L;

        Brecha(long ultimo, long llega) {
            super("faltan entradas entre " + ultimo + " y " + llega);
        }
    }

    private final int maxFilas;
    private final ArrayDeque<Fila> filas = new ArrayDeque<>(); // la más reciente al frente
    private final Map<Integer, String> personas = new HashMap<>();
    private final Map<Integer, String> camaras = new HashMap<>();
    /** URL de cada cámara del catálogo vigente (para tomar fotos de alta desde ella). */
    private final Map<Integer, String> urls = new HashMap<>();
    /** Nombres vistos en entradas {@code CAMERA_ADD}, para filas de cámaras que ya no están en el catálogo. */
    private final Map<Integer, String> camarasVistas = new HashMap<>();
    private boolean iniciado;
    private String corrida = "";
    private long indiceCatalogo;
    private long ultimo;
    private long versionEmbeddings;
    private long versionDetector;
    private long sinteticas;
    private long cambios;

    public ModeloVigilante() {
        this(MAX_FILAS);
    }

    public ModeloVigilante(int maxFilas) {
        this.maxFilas = maxFilas;
    }

    /**
     * Carga el catálogo al índice {@code c.indice}. Las entradas se aplicarán a partir de {@code desde + 1}; las que
     * no pasen del índice del catálogo dan filas pero no vuelven a cambiar personas ni cámaras.
     */
    public synchronized void iniciar(Mensajes.Catalogo c, long desde, String corrida) {
        reiniciar();
        this.iniciado = true;
        this.corrida = corrida;
        this.indiceCatalogo = c.indice;
        this.ultimo = desde;
        this.versionEmbeddings = c.versionEmbeddings;
        this.versionDetector = c.versionDetector;
        personas.putAll(c.personas);
        for (Mensajes.Camara k : c.camaras) {
            camaras.put(k.id, k.nombre);
            urls.put(k.id, k.url);
        }
        cambios++;
    }

    /** Olvida todo (otra corrida del clúster o recarga pedida por el usuario). */
    public synchronized void reiniciar() {
        filas.clear();
        personas.clear();
        camaras.clear();
        urls.clear();
        camarasVistas.clear();
        iniciado = false;
        corrida = "";
        indiceCatalogo = 0;
        ultimo = 0;
        versionEmbeddings = 0;
        versionDetector = 0;
        sinteticas = 0;
        cambios++;
    }

    /**
     * Aplica la entrada del índice {@code indice}. Una ya aplicada se ignora; si se salta alguna, {@link Brecha}
     * (la sesión vuelve a suscribirse desde el último índice).
     */
    public synchronized void aplicar(long indice, byte[] entrada) throws Brecha {
        if (!iniciado || indice <= ultimo) return;
        if (indice != ultimo + 1) throw new Brecha(ultimo, indice);
        ultimo = indice;
        try {
            Entradas.Sobre s = Entradas.sobre(entrada);
            boolean posterior = indice > indiceCatalogo;
            switch (s.tipo) {
                case Entradas.DETECTION:
                    agregar(indice, Entradas.deteccion(s.cuerpo));
                    break;
                case Entradas.PERSON_ADD:
                    if (posterior) {
                        personas.put(personas.size() + 1, Entradas.nombrePersona(s.cuerpo));
                        cambios++;
                    }
                    break;
                case Entradas.CAMERA_ADD: {
                    Mensajes.Camara k = Entradas.altaCamara(s.cuerpo);
                    camarasVistas.put(k.id, k.nombre);
                    if (posterior) {
                        camaras.put(k.id, k.nombre);
                        urls.put(k.id, k.url);
                    }
                    cambios++;
                    break;
                }
                case Entradas.CAMERA_REMOVE:
                    if (posterior) {
                        int baja = Entradas.bajaCamara(s.cuerpo);
                        camaras.remove(baja);
                        urls.remove(baja);
                        cambios++;
                    }
                    break;
                case Entradas.MODEL_ACTIVE:
                    if (posterior) {
                        if (Entradas.tipoModelo(s.cuerpo) == 1) versionDetector++;
                        else versionEmbeddings++;
                        cambios++;
                    }
                    break;
                default:
                    // lápidas, registros manuales y demás: no dan filas
                    break;
            }
        } catch (MalFormada e) {
            // Una entrada que este cliente no entiende no detiene la tabla: el índice ya cuenta como recibido.
        }
    }

    private void agregar(long indice, Entradas.Deteccion d) {
        if (d.sintetica()) {
            sinteticas++;
            return;
        }
        String camara = nombreCamara(indice, d.camara);
        for (int k = 0; k < d.cajas.length; k++) {
            int id = d.cajas[k].persona;
            String nombre = null;
            if (id != 0) nombre = personas.containsKey(id) ? personas.get(id) : "persona " + id;
            filas.addFirst(new Fila(indice, k, d, camara, nombre));
        }
        while (filas.size() > maxFilas) filas.removeLast();
        cambios++;
    }

    private String nombreCamara(long indice, int id) {
        // En el historial manda lo visto hasta ese índice; en vivo, el catálogo al día.
        Map<Integer, String> primero = indice > indiceCatalogo ? camaras : camarasVistas;
        Map<Integer, String> segundo = indice > indiceCatalogo ? camarasVistas : camaras;
        String n = primero.get(id);
        if (n == null) n = segundo.get(id);
        return n == null ? "cámara " + id : n;
    }

    /** Copia de las filas, la más reciente primero. */
    public synchronized List<Fila> filas() {
        return new ArrayList<>(filas);
    }

    /** Sube cada vez que cambia algo visible; la interfaz solo redibuja si cambió. */
    public synchronized long cambios() {
        return cambios;
    }

    public synchronized boolean iniciado() {
        return iniciado;
    }

    public synchronized String corrida() {
        return corrida;
    }

    /** Último índice del log aplicado: desde aquí se pide {@code SUBSCRIBE}. */
    public synchronized long ultimoIndice() {
        return ultimo;
    }

    public synchronized Map<Integer, String> personas() {
        return new HashMap<>(personas);
    }

    /** Copia de las URL de las cámaras vigentes, por número. */
    public synchronized Map<Integer, String> urlsCamaras() {
        return new java.util.TreeMap<>(urls);
    }

    public synchronized Map<Integer, String> camaras() {
        return new HashMap<>(camaras);
    }

    public synchronized long versionEmbeddings() {
        return versionEmbeddings;
    }

    public synchronized long versionDetector() {
        return versionDetector;
    }

    /** Detecciones del benchmark recibidas (no se muestran: no tienen rostro ni frame). */
    public synchronized long sinteticas() {
        return sinteticas;
    }
}
