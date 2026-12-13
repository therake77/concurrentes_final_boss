package mainserver.ia;

import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import mainserver.T;
import mainserver.node.Hex;
import mainserver.wire.FrameCodec;
import mainserver.wire.IaType;

/**
 * {@code MainServer} ↔ {@code AIController} (interfaces.md §3): las cargas contra los ejemplos en hexadecimal del
 * contrato (copiados aquí: las pruebas no leen {@code docs/}) y el cliente contra {@link ControladorFalso}.
 */
public final class IaTests {
    private IaTests() {}

    static byte[] sha(String texto) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(texto.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    static String trama(int tipo, byte[] carga) {
        return hex(FrameCodec.encode(tipo, carga));
    }

    static String sinEspacios(String s) {
        return s.replace(" ", "");
    }

    public static void main(String[] args) throws Exception {
        run();
        System.out.println();
        System.out.println("ia: " + T.passed + " pasaron, " + T.failed + " fallaron");
        System.exit(T.failed == 0 ? 0 : 1);
    }

    public static void run() throws Exception {
        test("§3 AI_HELLO y AI_WELCOME", () -> {
            eq(sinEspacios("00 00 00 09 90 01 00 05 64 65 6d 6f 31"), trama(IaType.AI_HELLO, MensajesIA.hello(1, "demo1")));
            MensajesIA.Bienvenida b = MensajesIA.welcome(unhex("00 01 41 00 03 00 01"));
            eq("A", b.idController());
            eq(3, b.workersEmbed());
            eq(1, b.workersGrad());
        });
        test("§3 GET_MODEL y MODEL_PART", () -> {
            eq(sinEspacios("00 00 00 2e 92 00 00 00 00 00 00 00 05 01 00 00 00 20 3c 2d 49 3a 01 a7 5b fe cc 82 d8 6c eb 18 0a 13 18 d5 0f 3e c9 ae 1a 8c a9 ec a8 d2 6e 52 79 06"),
                    trama(IaType.GET_MODEL, MensajesIA.getModel(5, 1, sha("det"))));
            byte[] parte = unhex("00 00 00 00 00 00 00 05 01 00 00 00 20 3c 2d 49 3a 01 a7 5b fe cc 82 d8 6c eb 18 0a 13 18 d5 0f 3e c9 ae 1a 8c a9 ec a8 d2 6e 52 79 06 00 00 00 00 00 00 00 01 00 00 00 04 43 55 42 57");
            MensajesIA.Parte p = MensajesIA.modelPart(parte);
            eq(5L, p.reqId());
            eq(1, p.tipo());
            eq(0L, p.parte());
            eq(1L, p.total());
            eq("CUBW", new String(p.datos(), java.nio.charset.StandardCharsets.US_ASCII));
        });
        test("§3 EMBED y EMBED_RESULT", () -> {
            byte[] recorte = new byte[4096];
            String t = trama(IaType.EMBED, MensajesIA.embed(6, sha("emb2"), List.of(recorte)));
            String cabecera = sinEspacios("00 00 10 33 94 00 00 00 00 00 00 00 06 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5 00 01 00 00 10 00");
            check(t.startsWith(cabecera), "cabecera de EMBED");
            eq(cabecera.length() + 2 * 4096, t.length());
            StringBuilder r = new StringBuilder(sinEspacios("00 00 00 00 00 00 00 06 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5 00 01 00 00 00 80 3f 80 00 00"));
            for (int i = 0; i < 127; i++) r.append("00000000");
            MensajesIA.Resultado res = MensajesIA.embedResult(unhex(r.toString()));
            eq(6L, res.reqId());
            eq(1, res.vectores().length);
            eq(1f, res.vectores()[0][0]);
            eq(0f, res.vectores()[0][127]);
            check(sinEspacios("00 00 02 33").equals(hex(FrameCodec.encode(IaType.EMBED_RESULT, unhex(r.toString()))).substring(0, 8)),
                    "largo de EMBED_RESULT");
        });
        test("§3 VERSION_NOT_LOADED y BUSY llevan el reqId primero", () -> {
            eq(6L, MensajesIA.reqId(unhex("00 00 00 00 00 00 00 06 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5")));
            eq(6L, MensajesIA.reqId(unhex("00 00 00 00 00 00 00 06")));
        });
        test("§3 TRAIN, TRAIN_ACK, TRAIN_STATUS y MODEL_READY", () -> {
            byte[] params = unhex("02 02 00 06 65 6d 62 2d 76 31 00 00 00 20 b7 77 e4 6a b3 02 83 00 f2 70 54 31 d4 39 50 35 1b b1 6c 8a 3a 6b 12 9c 22 bf eb 1a 50 9b e1 db 00 00 00 00 00 00 00 14 00 00 00 80 3c 23 d7 0a 3f 66 66 66 3a 03 12 6f 00 00 00 00 00 00 00 2a 00 00");
            eq(sinEspacios("00 00 00 65 98 00 00 00 00 00 00 00 07 00 00 00 00 00 00 00 0e 00 00 00 50") + hex(params),
                    trama(IaType.TRAIN, MensajesIA.train(7, 14, params)));
            MensajesIA.Ack a = MensajesIA.trainAck(unhex("00 00 00 00 00 00 00 07 00 00 00 00 00 00 00 0e 00"));
            eq(14L, a.jobId());
            eq(0, a.estado());
            MensajesIA.EstadoEntrenamiento e = MensajesIA.trainStatus(unhex("00 00 00 00 00 00 00 0e 01 00 00 00 03 00 00 00 14 40 20 00 00 3e cc cc cd"));
            eq(1, e.estado());
            eq(3L, e.epoca());
            eq(20L, e.epocasTotales());
            eq(2.5f, e.perdida());
            eq(0.4f, e.exactitud());
            MensajesIA.ModeloListo m = MensajesIA.modelReady(unhex("00 00 00 00 00 00 00 0e 02 00 00 00 20 ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5"));
            eq(14L, m.jobId());
            eq(2, m.tipo());
            T.eq(sha("emb2"), m.sha());
        });

        test("cliente: EMBED en orden y reparto entre controllers", () -> {
            try (ControladorFalso a = new ControladorFalso("A"); ControladorFalso b = new ControladorFalso("B");
                    ClienteIA c = cliente(a, b)) {
                esperarConexion(c, 2);
                for (int k = 0; k < 6; k++) {
                    float[][] v = c.embed(sha("emb"), recortes(1, 2, 3), 2000).get(3, TimeUnit.SECONDS);
                    eq(3, v.length);
                    for (int i = 0; i < 3; i++) eq(1f, v[i][i + 1]);
                }
                check(a.embeds.get() > 0 && b.embeds.get() > 0, "reparte: A " + a.embeds + ", B " + b.embeds);
            }
        });
        test("cliente: un controller mudo vence el plazo y se reintenta en el otro", () -> {
            try (ControladorFalso a = new ControladorFalso("A"); ControladorFalso b = new ControladorFalso("B");
                    ClienteIA c = cliente(a, b)) {
                esperarConexion(c, 2);
                a.modo = ControladorFalso.Modo.MUDO;
                for (int k = 0; k < 4; k++) {
                    eq(1, c.embed(sha("emb"), recortes(9), 5000).get(6, TimeUnit.SECONDS).length);
                }
            }
        });
        test("cliente: VERSION_NOT_LOADED se reintenta; BUSY termina en Ocupado", () -> {
            try (ControladorFalso a = new ControladorFalso("A"); ClienteIA c = cliente(a)) {
                esperarConexion(c, 1);
                a.sinCargarRestantes.set(2);
                eq(1, c.embed(sha("emb"), recortes(4), 5000).get(6, TimeUnit.SECONDS).length);
                eq(3, a.embeds.get());
                a.modo = ControladorFalso.Modo.OCUPADO;
                try {
                    c.embed(sha("emb"), recortes(4), 5000).get(6, TimeUnit.SECONDS);
                    throw new AssertionError("debía fallar");
                } catch (ExecutionException e) {
                    check(e.getCause() instanceof ClienteIA.Ocupado, "Ocupado: " + e.getCause());
                }
            }
        });
        test("cliente: sin controllers falla con SinIA", () -> {
            try (ClienteIA c = new ClienteIA(List.of("127.0.0.1:1"), 1, "prueba", ClienteIA.Plazos.porDefecto())) {
                c.iniciar();
                check(!c.disponible(), "no disponible");
                try {
                    c.embed(new byte[32], recortes(1), 500).get(2, TimeUnit.SECONDS);
                    throw new AssertionError("debía fallar");
                } catch (ExecutionException e) {
                    check(e.getCause() instanceof ClienteIA.SinIA, "SinIA: " + e.getCause());
                }
            }
        });
        test("cliente: GET_MODEL por partes, comprobado contra el SHA-256", () -> {
            try (ControladorFalso a = new ControladorFalso("A"); ClienteIA c = cliente(a)) {
                esperarConexion(c, 1);
                byte[] modelo = new byte[2_500_000];
                new java.util.Random(1).nextBytes(modelo);
                byte[] s = MessageDigest.getInstance("SHA-256").digest(modelo);
                a.modelos.put(Hex.of(s), modelo);
                a.largoParte = 900_000;
                T.eq(modelo, c.modelo(1, s).get(10, TimeUnit.SECONDS));
                // Un modelo que no está: el controller responde ERROR y el cliente se rinde.
                CompletableFuture<byte[]> f = c.modelo(1, sha("otro"));
                try {
                    f.get(15, TimeUnit.SECONDS);
                    throw new AssertionError("debía fallar");
                } catch (ExecutionException e) {
                    check(e.getCause() instanceof ClienteIA.SinIA, "SinIA: " + e.getCause());
                }
            }
        });
        test("cliente: TRAIN con TRAIN_ACK y MODEL_READY a los oyentes", () -> {
            try (ControladorFalso a = new ControladorFalso("A"); ClienteIA c = cliente(a)) {
                CompletableFuture<MensajesIA.ModeloListo> listo = new CompletableFuture<>();
                c.oyente(new ClienteIA.Oyente() {
                    @Override
                    public void modeloListo(MensajesIA.ModeloListo m) {
                        listo.complete(m);
                    }
                });
                esperarConexion(c, 1);
                eq(14L, c.entrenar(14, new byte[] {1, 2}).get(5, TimeUnit.SECONDS).jobId());
                a.modeloListo(14, 2, sha("emb2"));
                eq(14L, listo.get(5, TimeUnit.SECONDS).jobId());
            }
        });
    }

    static ClienteIA cliente(ControladorFalso... cs) {
        List<String> d = new ArrayList<>();
        for (ControladorFalso c : cs) d.add(c.direccion());
        ClienteIA c = new ClienteIA(d, 1, "prueba", new ClienteIA.Plazos(300, 100, 5000, 2000, 1000));
        c.iniciar();
        return c;
    }

    static void esperarConexion(ClienteIA c, int n) throws InterruptedException {
        for (int i = 0; i < 100 && c.conectados().size() < n; i++) Thread.sleep(50);
        eq(n, c.conectados().size());
    }

    static List<byte[]> recortes(int... primeros) {
        List<byte[]> l = new ArrayList<>();
        for (int p : primeros) {
            byte[] r = new byte[4096];
            r[0] = (byte) p;
            l.add(r);
        }
        return l;
    }
}
