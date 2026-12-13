package mainserver.monitor;

import java.util.List;
import java.util.function.Consumer;
import mainserver.camaras.EstadoCamara;
import mainserver.reconocimiento.VistaCamaras;

/**
 * Lo que leen los monitores de una instancia (D-36). Todo devuelve copias: el monitor nunca frena el pipeline ni el
 * aplicador.
 */
public interface Fuente {
    /** Entrada del log ya aplicada: índice, bytes originales y resultado de la máquina de estados. */
    record Entrada(long indice, byte[] bytes, int resultado) {}

    int idInstancia();

    /** Una línea con el estado del nodo: algoritmo, rol, líder, índice confirmado, {@code hashHistorial}. */
    String estadoNodo();

    /** Avisa cada entrada aplicada (desde el aplicador: el oyente solo encola). */
    void alAplicar(Consumer<Entrada> oyente);

    /** Las últimas {@code n} entradas ya aplicadas, para llenar el monitor al abrirlo. */
    List<Entrada> recientes(int n);

    /** Nombre de una persona registrada, o {@code null}. */
    String nombre(int personaId);

    /** Nombre de una cámara del catálogo, o {@code null}. */
    String nombreCamara(int camara);

    /** Último frame procesado de cada cámara de esta instancia (vacío si el módulo de cámaras no corre). */
    List<VistaCamaras.Fotograma> fotogramas();

    List<EstadoCamara> camaras();
}
