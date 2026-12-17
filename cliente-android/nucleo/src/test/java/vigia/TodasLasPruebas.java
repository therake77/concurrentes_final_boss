package vigia;

/** Pruebas del núcleo en la JVM: {@code ./build.sh test}. */
public final class TodasLasPruebas {
    private TodasLasPruebas() {}

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        System.out.println("== protocolo");
        PruebasProtocolo.correr();
        System.out.println("== modelo");
        PruebasModelo.correr();
        System.out.println("== almacén y utilidades");
        PruebasUtiles.correr();
        System.out.println("== sesión del vigilante");
        PruebasSesion.correr();
        System.out.println("== registros y alta");
        PruebasEscritura.correr();
        System.out.println("== cámara del celular");
        PruebasCamara.correr();
        System.out.println("== imagen de la cámara (NV21)");
        PruebasNv21.correr();
        System.out.println(T.fallos == 0 ? "OK: " + T.casos + " casos" : "FALLAN " + T.fallos + " de " + T.casos);
        System.exit(T.fallos == 0 ? 0 : 1);
    }
}
