package consola;

/** Corre todas las pruebas unitarias de la consola y el agente (sin JUnit). Código de salida 1 si alguna falla. */
public final class PruebasTodas {
    private PruebasTodas() {}

    public static void main(String[] args) {
        PruebasProtocolo.correr();
        PruebasRecursos.correr();
        PruebasAgente.correr();
        PruebasCentral.correr();
        int codigo = T.resumen();
        System.exit(codigo);
    }
}
