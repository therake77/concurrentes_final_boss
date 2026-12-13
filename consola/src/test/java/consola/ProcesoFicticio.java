package consola;

/**
 * Proceso de mentira para las pruebas del agente: escribe una línea por la salida estándar y otra por la de error
 * cada 50 ms y vive hasta que lo matan. Con {@code salir-ya} termina de inmediato con código 3 (falla al arrancar).
 */
public final class ProcesoFicticio {
    private ProcesoFicticio() {}

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("salir-ya")) {
            System.err.println("me voy");
            System.exit(3);
        }
        System.out.println("listo " + String.join(",", args));
        for (int i = 0; ; i++) {
            System.out.println("salida " + i);
            System.err.println("error " + i);
            Thread.sleep(50);
        }
    }
}
