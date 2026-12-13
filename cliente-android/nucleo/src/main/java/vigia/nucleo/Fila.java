package vigia.nucleo;

/** Una fila de la tabla del vigilante: una cara de una {@code DETECTION} confirmada. Inmutable. */
public final class Fila {
    /** Índice de la entrada en el log. */
    public final long indice;
    /** Posición de la caja dentro de la detección. */
    public final int numeroCaja;
    public final Entradas.Deteccion deteccion;
    public final String camara;
    /** Nombre de la persona, o {@code null} si es desconocido. */
    public final String persona;

    Fila(long indice, int numeroCaja, Entradas.Deteccion deteccion, String camara, String persona) {
        this.indice = indice;
        this.numeroCaja = numeroCaja;
        this.deteccion = deteccion;
        this.camara = camara;
        this.persona = persona;
    }

    public Entradas.Caja caja() {
        return deteccion.cajas[numeroCaja];
    }

    public String nombre() {
        return persona == null ? "desconocido" : persona;
    }

    /** Identifica la fila: una detección tiene como mucho 32 cajas. */
    public long clave() {
        return indice * 64 + numeroCaja;
    }
}
