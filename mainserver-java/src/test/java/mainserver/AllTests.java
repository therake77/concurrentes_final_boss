package mainserver;

/** Pruebas de las piezas comunes: cable y configuración. */
public final class AllTests {
    private AllTests() {}

    public static void main(String[] args) {
        WireTests.run();
        ConfigTests.run();
        System.out.println();
        System.out.println("comunes: " + T.passed + " pasaron, " + T.failed + " fallaron");
        System.exit(T.failed == 0 ? 0 : 1);
    }
}
