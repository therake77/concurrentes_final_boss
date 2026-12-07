package mainserver.nodo;

import mainserver.T;

/** Pruebas del nodo Java (mainserver.node, mainserver.raft, mainserver.vr, mainserver.tendermint), aparte de las comunes (mainserver.AllTests). */
public final class NodoTests {
    private NodoTests() {}

    public static void main(String[] args) throws Exception {
        NucleoTests.run();
        RaftTests.run();
        VrTests.run();
        TendermintTests.run();
        ArchivosTests.run();
        System.out.println();
        System.out.println("nodo: " + T.passed + " pasaron, " + T.failed + " fallaron");
        System.exit(T.failed == 0 ? 0 : 1);
    }
}
