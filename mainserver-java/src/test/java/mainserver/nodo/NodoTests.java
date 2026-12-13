package mainserver.nodo;

import mainserver.T;

/** Pruebas del nodo Java (mainserver.node, mainserver.vr, mainserver.tendermint, mainserver.narwhal, mainserver.hotstuff), aparte de las comunes (mainserver.AllTests). */
public final class NodoTests {
    private NodoTests() {}

    public static void main(String[] args) throws Exception {
        NucleoTests.run();
        VrTests.run();
        TendermintTests.run();
        NarwhalTests.run();
        HotStuffTests.run();
        ArchivosTests.run();
        System.out.println();
        System.out.println("nodo: " + T.passed + " pasaron, " + T.failed + " fallaron");
        System.exit(T.failed == 0 ? 0 : 1);
    }
}
