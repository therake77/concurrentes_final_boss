package mainserver.reconocimiento;

import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import java.security.MessageDigest;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import mainserver.T;
import mainserver.camaras.Asignacion;
import mainserver.camaras.ImagenGris;
import mainserver.monitor.ResumenEntrada;
import mainserver.wire.Sobre;

/**
 * Pipeline de reconocimiento: asignación de cámaras (D-12), filtro temporal (D-15), galería (D-10), cuerpo de
 * {@code DETECTION} contra el kit de {@code maquina-estados.md} §7 (copiado aquí) y el pipeline completo con el
 * detector real si está {@code DETECTOR_LIB}.
 */
public final class ReconocimientoTests {
    private ReconocimientoTests() {}

    public static void main(String[] args) throws Exception {
        run();
        System.out.println();
        System.out.println("reconocimiento: " + T.passed + " pasaron, " + T.failed + " fallaron");
        System.exit(T.failed == 0 ? 0 : 1);
    }

    static FiltroTemporal.Cara cara(int x, int persona, float sim) {
        return new FiltroTemporal.Cara(x, 10, 50, 50, persona, sim);
    }

    public static void run() throws Exception {
        test("D-12: dueño = primera viva desde c mod N (resto 0 = instancia N)", () -> {
            Set<Integer> todas = Set.of(1, 2, 3, 4);
            eq(1, Asignacion.dueno(1, 4, todas::contains));
            eq(3, Asignacion.dueno(3, 4, todas::contains));
            eq(4, Asignacion.dueno(4, 4, todas::contains));
            eq(1, Asignacion.dueno(5, 4, todas::contains));
            Set<Integer> sin2 = Set.of(1, 3, 4);
            eq(3, Asignacion.dueno(2, 4, sin2::contains));
            eq(3, Asignacion.dueno(6, 4, sin2::contains));
            Set<Integer> sin4y1 = Set.of(2, 3);
            eq(2, Asignacion.dueno(4, 4, sin4y1::contains));
            eq(0, Asignacion.dueno(4, 4, x -> false));
            // Con c = 3…48 cámaras y las 4 vivas, cada instancia recibe c/4.
            int[] cuenta = new int[5];
            for (int c = 1; c <= 48; c++) cuenta[Asignacion.dueno(c, 4, todas::contains)]++;
            eq(12, cuenta[1]);
            eq(12, cuenta[4]);
        });

        test("filtro: confirma con 2 de 3 frames y emite una vez por persona", () -> {
            FiltroTemporal f = new FiltroTemporal(15_000, 2, 3, 0.3, false);
            eq(List.of(), f.procesar(0, List.of(cara(10, 7, 0.9f))));
            eq(List.of(0), f.procesar(300, List.of(cara(10, 7, 0.9f))));
            eq(List.of(), f.procesar(600, List.of(cara(10, 7, 0.9f))));
            eq(List.of(), f.procesar(20_000, List.of(cara(10, 7, 0.9f)))); // sigue a la vista... pero pasó T sin verla
            eq(List.of(0), f.procesar(20_300, List.of(cara(10, 7, 0.9f)))); // otra aparición, confirmada
        });
        test("filtro: mientras siga a la vista el reloj se reinicia y no repite", () -> {
            FiltroTemporal f = new FiltroTemporal(1000, 2, 3, 0.3, false);
            int eventos = 0;
            for (int t = 0; t < 10_000; t += 300) eventos += f.procesar(t, List.of(cara(10, 5, 0.8f))).size();
            eq(1, eventos);
        });
        test("filtro: un solo frame no confirma (falso positivo de un frame)", () -> {
            FiltroTemporal f = new FiltroTemporal(15_000, 2, 3, 0.3, false);
            eq(List.of(), f.procesar(0, List.of(cara(10, 3, 0.9f))));
            eq(List.of(), f.procesar(300, List.of()));
            eq(List.of(), f.procesar(600, List.of()));
            eq(List.of(), f.procesar(900, List.of(cara(10, 3, 0.9f))));
        });
        test("filtro: desconocidos agrupados por superposición de cajas", () -> {
            FiltroTemporal f = new FiltroTemporal(15_000, 2, 3, 0.3, false);
            eq(List.of(), f.procesar(0, List.of(cara(10, 0, 0.1f), cara(300, 0, 0.1f))));
            eq(List.of(0, 1), f.procesar(300, List.of(cara(14, 0, 0.1f), cara(296, 0, 0.1f))));
            eq(List.of(), f.procesar(600, List.of(cara(18, 0, 0.1f), cara(300, 0, 0.1f))));
            eq(List.of(), f.procesar(900, List.of(cara(600, 0, 0.1f)))); // otra persona: primera vez
        });
        test("filtro: modo sin filtro, todo es evento (D-15)", () -> {
            FiltroTemporal f = FiltroTemporal.porDefecto(true);
            eq(List.of(0, 1), f.procesar(0, List.of(cara(10, 1, 0.9f), cara(300, 0, 0.1f))));
            eq(List.of(0, 1), f.procesar(1, List.of(cara(10, 1, 0.9f), cara(300, 0, 0.1f))));
        });

        test("galería: la mejor sobre el umbral gana; si no, desconocido", () -> {
            float[] e1 = new float[128];
            e1[0] = 1;
            float[] e2 = new float[128];
            e2[1] = 1;
            Galeria g = new Galeria(1, new byte[32], List.of(new Galeria.Persona(1, "Ana", e1), new Galeria.Persona(2, "Beto", e2)));
            float[] v = new float[128];
            v[0] = 0.8f;
            v[1] = 0.6f;
            Galeria.Coincidencia m = g.comparar(v, 0.5f);
            eq(1, m.personaId());
            eq("Ana", m.nombre());
            check(Math.abs(m.similitud() - 0.8f) < 1e-6, "similitud " + m.similitud());
            eq(0, g.comparar(v, 0.9f).personaId());
            eq(0, Galeria.VACIA.comparar(v, 0.5f).personaId());
            float[] p = Galeria.prototipo(List.of(e1, e2));
            check(Math.abs(p[0] - Math.sqrt(0.5)) < 1e-6 && Math.abs(p[1] - Math.sqrt(0.5)) < 1e-6, "prototipo normalizado");
        });

        test("cuerpo de DETECTION igual al del kit (maquina-estados.md §7, entrada 6)", () -> {
            byte[] entrada = unhex("0100116d73312d31373333363030303030303030000000000000000201000100000193a29e3ea0000000010000002070149fad0bf579bf60634621c2b2a80490b624c014d3d716deaf7b5db698a16300010064005000400040000000013f547ae1");
            Sobre s = Sobre.decodificar(entrada);
            byte[] shaFrame = MessageDigest.getInstance("SHA-256").digest("frame1".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] cuerpo = Reconocimiento.cuerpoDeteccion(1, 1, 0x193a29e3ea0L, 1, shaFrame,
                    List.of(new FiltroTemporal.Cara(100, 80, 64, 64, 1, Float.intBitsToFloat(0x3f547ae1))));
            eq(hex(s.cuerpo()), hex(cuerpo));
        });

        test("monitor: resumen de las entradas del kit", () -> {
            byte[] det = unhex("0100116d73312d31373333363030303030303030000000000000000201000100000193a29e3ea0000000010000002070149fad0bf579bf60634621c2b2a80490b624c014d3d716deaf7b5db698a16300010064005000400040000000013f547ae1");
            ResumenEntrada.Texto t = ResumenEntrada.resumir(det, 0, id -> id == 1 ? "Ana" : null, c -> c == 1 ? "Puerta" : null);
            eq("DETECTION", t.tipo());
            check(t.resumen().contains("Ana 0.83") && t.resumen().contains("Puerta"), t.resumen());
            byte[] baja = unhex("0800116d73312d3137333336303030303030303000000000000000050201");
            check(ResumenEntrada.resumir(baja, 0, x -> null, x -> null).resumen().contains("instancia 2 sin latidos"), "INSTANCE_DOWN");
            eq("CAMPO_INVÁLIDO", ResumenEntrada.resumir(unhex("02001a616e642d31613262336334642d3137333336303030303030303000000000000000020000"), 31, x -> null, x -> null).resultado());
            eq("sobre ilegible", ResumenEntrada.resumir(unhex("ff"), 1, x -> null, x -> null).resumen());
        });

        String lib = System.getenv("DETECTOR_LIB");
        if (lib == null || lib.isBlank()) {
            System.out.println("  omitida: pipeline con el detector real (falta DETECTOR_LIB)");
        } else {
            test("pipeline: detector real, embeddings, filtro y DETECTION", () -> pipeline(lib));
        }
    }

    /** Modelo cuadrado de {@code DetectorTests} (el mismo de {@code detector-rust/pruebas/java}). */
    static byte[] modeloCuadrado() throws Exception {
        java.lang.reflect.Method m = Class.forName("mainserver.detector.DetectorTests").getDeclaredMethod("modeloCuadrado");
        m.setAccessible(true);
        return (byte[]) m.invoke(null);
    }

    static void pipeline(String lib) throws Exception {
        byte[] pesos = modeloCuadrado();
        byte[] shaDet = MessageDigest.getInstance("SHA-256").digest(pesos);
        byte[] shaEmb = new byte[32];
        shaEmb[0] = 9;
        // El embedding falso depende del primer píxel del recorte: la galería tiene a "Ana" con ese vector.
        List<byte[]> pedidos = new CopyOnWriteArrayList<>();
        List<byte[]> propuestas = new CopyOnWriteArrayList<>();
        float[] proto = new float[128];
        proto[0] = 1;
        Galeria g = new Galeria(1, shaEmb, List.of(new Galeria.Persona(1, "Ana", proto)));
        Reconocimiento.Estado estado = new Reconocimiento.Estado() {
            @Override
            public byte[] shaDetector() {
                return shaDet;
            }

            @Override
            public Galeria galeria() {
                return g;
            }
        };
        Reconocimiento.Servicios serv = new Reconocimiento.Servicios() {
            @Override
            public CompletableFuture<float[][]> embed(byte[] sha, List<byte[]> recortes) {
                pedidos.addAll(recortes);
                float[][] v = new float[recortes.size()][128];
                for (float[] x : v) x[0] = 1;
                return CompletableFuture.completedFuture(v);
            }

            @Override
            public CompletableFuture<byte[]> guardarFrame(byte[] jpeg) {
                return CompletableFuture.completedFuture(new byte[32]);
            }

            @Override
            public CompletableFuture<Integer> proponerDeteccion(byte[] cuerpo) {
                propuestas.add(cuerpo);
                return CompletableFuture.completedFuture(0);
            }
        };
        ModelosDetector modelos = new ModelosDetector(lib, 32, sha -> CompletableFuture.completedFuture(pesos));
        Reconocimiento r = new Reconocimiento(new Reconocimiento.Parametros(2, 0.5f, 0.5f, 15_000, false, 1000),
                estado, serv, modelos, new VistaCamaras());
        ImagenGris img = frameConCuadrado();
        byte[] jpeg = new byte[] {1};
        // El primer frame inicia la carga del modelo (asíncrona; aquí inmediata) y no detecta.
        r.recibir(3, 1000, img, jpeg);
        for (int i = 0; i < 4; i++) r.recibir(3, 2000 + 300 * i, img, jpeg);
        check(!pedidos.isEmpty(), "pidió embeddings");
        eq(4096, pedidos.get(0).length);
        eq(1, propuestas.size());
        byte[] c = propuestas.get(0);
        eq(2, c[0] & 0xFF);                           // idInstancia
        eq(3, ((c[1] & 0xFF) << 8) | (c[2] & 0xFF));  // cámara
        VistaCamaras.Fotograma fg = r.vista().fotogramas().get(0);
        eq(1, fg.cajas().get(0).personaId());
        eq("Ana", fg.cajas().get(0).nombre());
        eq(5L, r.vista().contadores(3).procesados.get());
        eq(1L, r.vista().contadores(3).confirmadas.get());
        modelos.close();
    }

    /** Frame de 32×32 con el cuadrado que detecta el modelo de prueba (como {@code DetectorTests}). */
    static ImagenGris frameConCuadrado() throws Exception {
        java.lang.reflect.Method m = Class.forName("mainserver.detector.DetectorTests").getDeclaredMethod("frame",
                int.class, int.class, int[][].class);
        m.setAccessible(true);
        return (ImagenGris) m.invoke(null, 32, 32, new int[][] {{8, 8}});
    }
}
