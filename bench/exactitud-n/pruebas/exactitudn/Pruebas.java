package exactitudn;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

/** Pruebas sin JUnit. Sale con código 1 si alguna falla. */
public final class Pruebas {
    private Pruebas() {}

    private static int bien;
    private static int mal;

    private interface Cuerpo {
        void correr() throws Exception;
    }

    private static void prueba(String nombre, Cuerpo c) {
        try {
            c.correr();
            bien++;
            System.out.println("  ok    " + nombre);
        } catch (Throwable t) {
            mal++;
            System.out.println("  FALLA " + nombre + ": " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void exigir(boolean c, String m) {
        if (!c) throw new AssertionError(m);
    }

    private static void igual(Object esperado, Object actual) {
        if (!esperado.equals(actual)) throw new AssertionError("esperado <" + esperado + "> y fue <" + actual + ">");
    }

    private static void igualBytes(byte[] esperado, byte[] actual) {
        exigir(Arrays.equals(esperado, actual), "bytes distintos:\n  " + Cable.hex(esperado) + "\n  " + Cable.hex(actual));
    }

    private static void cerca(double esperado, double actual, double tolerancia, String que) {
        exigir(Math.abs(esperado - actual) <= tolerancia,
                que + ": esperado " + esperado + " ± " + tolerancia + " y fue " + actual);
    }

    private static void lanza(Class<? extends Exception> tipo, Cuerpo c) throws Exception {
        try {
            c.correr();
        } catch (Exception e) {
            if (tipo.isInstance(e)) return;
            throw e;
        }
        throw new AssertionError("se esperaba " + tipo.getSimpleName());
    }

    // ---------------------------------------------------------------- ejemplos de interfaces.md §3

    private static final String SHA_EMB2 =
            "ea 7e df 45 50 c7 a2 2d 9e 2b 08 35 aa 7d 51 b3 6b 32 8c 04 3a ee 64 9f cd 01 b6 72 0d 0e 0c a5";
    private static final String HEX_AI_HELLO = "00 00 00 09 90 01 00 05 64 65 6d 6f 31";
    private static final String HEX_AI_WELCOME = "00 00 00 08 91 00 01 41 00 03 00 01";
    private static final String HEX_EMBED_SIN_RECORTE = "00 00 10 33 94 00 00 00 00 00 00 00 06 00 00 00 20 "
            + SHA_EMB2 + " 00 01 00 00 10 00";
    private static final String HEX_EMBED_RESULT_PRINCIPIO = "00 00 02 33 95 00 00 00 00 00 00 00 06 00 00 00 20 "
            + SHA_EMB2 + " 00 01 00 00 00 80 3f 80 00 00";
    private static final String HEX_SIN_MODELO = "00 00 00 2d 96 00 00 00 00 00 00 00 06 00 00 00 20 " + SHA_EMB2;
    private static final String HEX_BUSY = "00 00 00 09 97 00 00 00 00 00 00 00 06";
    private static final String HEX_ERROR_20 = "00 00 00 26 01 00 14 00 00 00 00 00 00 00 03 00 19 6c 61 20 66 6f 74 "
            + "6f 20 32 20 6e 6f 20 74 69 65 6e 65 20 72 6f 73 74 72 6f";

    private static byte[] unir(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static byte[] recorteEjemplo() {
        byte[] r = new byte[4096];
        for (int i = 0; i < r.length; i++) r[i] = (byte) i;
        return r;
    }

    private static byte[] embedResultEjemplo() {
        return unir(Cable.deHex(HEX_EMBED_RESULT_PRINCIPIO), new byte[127 * 4]);
    }

    private static Cable.Trama trama(byte[] enCable) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(enCable));
        Cable.Trama t = Cable.leer(in);
        exigir(in.read() < 0, "sobran bytes después de la trama");
        return t;
    }

    private static void protocolo() {
        byte[] sha = Cable.deHex(SHA_EMB2);
        prueba("SHA-256 de 'emb2' es el de los ejemplos",
                () -> igualBytes(sha, Cable.sha256("emb2".getBytes(StandardCharsets.UTF_8))));
        prueba("AI_HELLO y AI_WELCOME coinciden con el hexadecimal", () -> {
            igualBytes(Cable.deHex(HEX_AI_HELLO), Cable.aiHello(1, "demo1").enCable());
            igualBytes(Cable.deHex(HEX_AI_WELCOME), Cable.aiWelcome("A", 3, 1).enCable());
            igual(new Cable.Saludo(1, "demo1"), Cable.leerAiHello(trama(Cable.deHex(HEX_AI_HELLO)).carga()));
            igual(new Cable.Bienvenida("A", 3, 1), Cable.leerAiWelcome(trama(Cable.deHex(HEX_AI_WELCOME)).carga()));
        });
        prueba("EMBED coincide con el hexadecimal", () -> {
            byte[] esperado = unir(Cable.deHex(HEX_EMBED_SIN_RECORTE), recorteEjemplo());
            igualBytes(esperado, Cable.embed(6, sha, List.of(recorteEjemplo())).enCable());
            Cable.Embed e = Cable.leerEmbed(trama(esperado).carga());
            igual(6L, e.reqId());
            igualBytes(sha, e.modelo());
            igual(1, e.recortes().size());
            igualBytes(recorteEjemplo(), e.recortes().get(0));
        });
        prueba("EMBED_RESULT coincide con el hexadecimal", () -> {
            float[] e0 = new float[128];
            e0[0] = 1;
            igualBytes(embedResultEjemplo(), Cable.embedResult(6, sha, new float[][] {e0}).enCable());
            Cable.ResultadoEmbed r = Cable.leerEmbedResult(trama(embedResultEjemplo()).carga());
            igual(6L, r.reqId());
            exigir(Arrays.equals(e0, r.vectores()[0]), "vector");
        });
        prueba("VERSION_NOT_LOADED y BUSY coinciden con el hexadecimal", () -> {
            igualBytes(Cable.deHex(HEX_SIN_MODELO), Cable.versionNotLoaded(6, sha).enCable());
            igualBytes(Cable.deHex(HEX_BUSY), Cable.busy(6).enCable());
            Cable.SinModelo s = Cable.leerVersionNotLoaded(trama(Cable.deHex(HEX_SIN_MODELO)).carga());
            igual(6L, s.reqId());
            igualBytes(sha, s.modelo());
            igual(6L, Cable.leerBusy(trama(Cable.deHex(HEX_BUSY)).carga()));
        });
        prueba("ERROR coincide con el ejemplo de §1.2", () -> {
            igualBytes(Cable.deHex(HEX_ERROR_20), Cable.error(20, 3, "la foto 2 no tiene rostro").enCable());
            igual(new Cable.Fallo(20, 3, "la foto 2 no tiene rostro"),
                    Cable.leerError(trama(Cable.deHex(HEX_ERROR_20)).carga()));
        });
        prueba("tramas y cargas mal formadas se rechazan", () -> {
            lanza(IOException.class, () -> trama(Cable.deHex("00 00 00 00 97")));
            lanza(IOException.class, () -> trama(Cable.deHex("00 10 00 02 97")));
            lanza(IOException.class, () -> Cable.leerBusy(new byte[9]));
            lanza(IOException.class, () -> Cable.leerBusy(new byte[7]));
            lanza(IllegalArgumentException.class, () -> Cable.embed(1, sha, List.of()));
            lanza(IllegalArgumentException.class,
                    () -> Cable.embed(1, sha, java.util.Collections.nCopies(65, recorteEjemplo())));
        });
    }

    // ---------------------------------------------------------------- archivos

    private static void archivos(Path temporal) {
        prueba("CUBS: ida y vuelta, y rechazo de archivos inválidos", () -> {
            byte[] datos = GeneradorSintetico.cubs(3, 4, 1, 1);
            Cubs c = Cubs.decodificar(datos);
            igual(3, c.nClases);
            igual(12, c.etiquetas.length);
            igual(2, c.etiquetas[11]);
            igualBytes(datos, Cubs.codificar(c.nClases, c.etiquetas, c.recortes));
            // Cabecera exacta de §7.5: magic, version 1, tipo 2, 64, 64, nClases 3, nMuestras 12.
            igualBytes(Cable.deHex("43554253 00000001 00000002 00000040 00000040 00000003 0000000c"),
                    Arrays.copyOf(datos, 28));
            lanza(IOException.class, () -> Cubs.decodificar(Arrays.copyOf(datos, datos.length - 1)));
            byte[] detector = datos.clone();
            detector[11] = 1;
            lanza(IOException.class, () -> Cubs.decodificar(detector));
            byte[] otro = datos.clone();
            otro[0] = 'X';
            lanza(IOException.class, () -> Cubs.decodificar(otro));
        });
        prueba("caché de vectores: ida y vuelta, y rechazo de truncados", () -> {
            float[][] v = {SimuladorAI.embedding(recorteEjemplo()), SimuladorAI.embedding(new byte[4096])};
            Vectores a = new Vectores(Cable.sha256(new byte[1]), Cable.sha256(new byte[2]), new int[] {5, 9}, v);
            Path f = temporal.resolve("cache/x.vec");
            a.guardar(f);
            a.guardar(f);
            Vectores b = Vectores.leer(f);
            igualBytes(a.shaDataset(), b.shaDataset());
            igualBytes(a.shaModelo(), b.shaModelo());
            exigir(Arrays.equals(a.etiquetas(), b.etiquetas()), "etiquetas");
            exigir(Arrays.deepEquals(a.v(), b.v()), "vectores");
            byte[] datos = Files.readAllBytes(f);
            Files.write(f, Arrays.copyOf(datos, datos.length - 3));
            lanza(IOException.class, () -> Vectores.leer(f));
        });
    }

    // ---------------------------------------------------------------- métricas

    private static float[] vec(double... x) {
        float[] v = new float[128];
        for (int i = 0; i < x.length; i++) v[i] = (float) x[i];
        return v;
    }

    private static float[] base(int i) {
        float[] v = new float[128];
        v[i] = 1;
        return v;
    }

    private static float[] alAzar(Random azar) {
        double[] x = new double[128];
        double n = 0;
        for (int i = 0; i < 128; i++) {
            x[i] = azar.nextGaussian();
            n += x[i] * x[i];
        }
        float[] v = new float[128];
        for (int i = 0; i < 128; i++) v[i] = (float) (x[i] / Math.sqrt(n));
        return v;
    }

    /** Fotos ortogonales entre personas e iguales dentro de cada una. */
    private static Conjunto separable(int personas, int fotos) {
        int[] e = new int[personas * fotos];
        float[][] v = new float[personas * fotos][];
        for (int i = 0; i < e.length; i++) {
            e[i] = i / fotos;
            v[i] = base(e[i]);
        }
        return Conjunto.de(e, v);
    }

    /** Vectores sin relación con la identidad. */
    private static Conjunto ruido(int personas, int fotos, long semilla) {
        Random azar = new Random(semilla);
        int[] e = new int[personas * fotos];
        float[][] v = new float[personas * fotos][];
        for (int i = 0; i < e.length; i++) {
            e[i] = i / fotos;
            v[i] = alAzar(azar);
        }
        return Conjunto.de(e, v);
    }

    private static void metricas() {
        prueba("métricas de un caso calculado a mano", () -> {
            float[][] galeria = {base(0), base(1)};
            float[][] conocidas = {base(0), vec(0.6, 0.8), vec(0.28, 0.96), vec(0.4, 0.3, Math.sqrt(0.75))};
            int[] verdad = {0, 0, 1, 0};
            float[][] desconocidas = {base(2), vec(0.8, 0.6)};
            Evaluacion.Comparacion c = Evaluacion.comparar(galeria, conocidas, verdad, desconocidas);
            double[] m = c.metricas(0.5);
            cerca(0.50, m[Evaluacion.IC], 0, "ic");
            cerca(0.25, m[Evaluacion.CONF], 0, "confusión");
            cerca(0.25, m[Evaluacion.FR], 0, "falso rechazo");
            cerca(0.50, m[Evaluacion.FA], 0, "falsa aceptación");
            cerca(0.75, m[Evaluacion.RANGO1], 0, "rango 1");
            cerca(0.50, m[Evaluacion.BAL], 0, "balanceada");
            m = c.metricas(0.9);
            cerca(0.50, m[Evaluacion.IC], 0, "ic");
            cerca(0.00, m[Evaluacion.CONF], 0, "confusión");
            cerca(0.50, m[Evaluacion.FR], 0, "falso rechazo");
            cerca(0.00, m[Evaluacion.FA], 0, "falsa aceptación");
            cerca(0.75, m[Evaluacion.BAL], 0, "balanceada");
            // Una similitud igual al umbral se acepta.
            cerca(0.25, c.metricas(1.0)[Evaluacion.IC], 0, "ic en el borde");
        });
        prueba("el prototipo es el promedio normalizado", () -> {
            float[] p = Conjunto.prototipo(new float[][] {base(0), base(1), base(5)}, new int[] {0, 1});
            cerca(Math.sqrt(0.5), p[0], 1e-7, "p0");
            cerca(Math.sqrt(0.5), p[1], 1e-7, "p1");
            cerca(0, p[5], 0, "p5");
            cerca(1, Conjunto.similitud(p, p), 1e-6, "norma");
        });
        prueba("las identidades se agrupan por etiqueta aunque vengan mezcladas", () -> {
            Conjunto c = Conjunto.de(new int[] {90, 7, 7, 90, 7}, new float[5][128]);
            igual(2, c.identidades());
            exigir(Arrays.equals(new int[] {1, 2, 4}, c.fotos[0]), "grupo 7");
            exigir(Arrays.equals(new int[] {0, 3}, c.fotos[1]), "grupo 90");
        });
        prueba("media y desviación muestral entre repeticiones", () -> {
            Evaluacion.Resultado r = new Evaluacion.Resultado(new int[] {2}, new int[0], new double[] {0.5}, 1, 3);
            double[] x = {0.2, 0.4, 0.9};
            for (int i = 0; i < 3; i++) r.valor[0][i] = new double[][] {{x[i], 0, 0, 0, 0, 0}};
            cerca(0.5, r.media(0, 0, 0), 1e-12, "media");
            cerca(Math.sqrt(0.13), r.desviacion(0, 0, 0), 1e-12, "desviación");
        });
        prueba("reparto: galería, desconocidos y fotos de alta no se solapan", () -> {
            // 6 personas con 8 fotos y 2 con solo 3: con k = 5 estas dos no pueden entrar a la galería.
            List<Integer> etiquetas = new ArrayList<>();
            for (int p = 0; p < 8; p++) for (int f = 0; f < (p < 6 ? 8 : 3); f++) etiquetas.add(p);
            Conjunto c = Conjunto.de(etiquetas.stream().mapToInt(Integer::intValue).toArray(),
                    new float[etiquetas.size()][128]);
            Evaluacion.Particion p = Evaluacion.particionar(c, 5, 3, 42);
            igual(3, p.desconocidas.length);
            igual(5, p.candidatas.length);
            Set<Integer> todas = new HashSet<>();
            for (int i : p.candidatas) exigir(i < 6 && todas.add(i), "candidata " + i);
            for (int i : p.desconocidas) exigir(todas.add(i), "repetida " + i);
            exigir(todas.contains(6) && todas.contains(7), "las de pocas fotos van a desconocidos");
            for (int i = 0; i < 8; i++) {
                int[] a = p.orden[i].clone();
                Arrays.sort(a);
                exigir(Arrays.equals(a, c.fotos[i]), "el orden es una permutación");
            }
        });
        prueba("datos separables: 100 % de identificación y 0 % de falsa aceptación", () -> {
            Evaluacion.Parametros p = new Evaluacion.Parametros();
            p.n = new int[] {1, 2, 10, 30};
            p.repeticiones = 8;
            p.taus = new double[] {0.5};
            Evaluacion.Resultado r = Evaluacion.ejecutar(separable(40, 10), p);
            igual(10, r.desconocidos);
            for (int i = 0; i < r.n.length; i++) {
                cerca(1, r.media(i, 0, Evaluacion.IC), 0, "ic");
                cerca(0, r.media(i, 0, Evaluacion.CONF), 0, "confusión");
                cerca(0, r.media(i, 0, Evaluacion.FR), 0, "falso rechazo");
                cerca(0, r.media(i, 0, Evaluacion.FA), 0, "falsa aceptación");
                cerca(1, r.media(i, 0, Evaluacion.RANGO1), 0, "rango 1");
                cerca(1, r.media(i, 0, Evaluacion.BAL), 0, "balanceada");
                cerca(0, r.desviacion(i, 0, Evaluacion.IC), 0, "desviación");
                igual(r.n[i] * 5, r.sondasConocidas[i][0]);
                igual(100, r.sondasDesconocidas[i][0]);
            }
        });
        prueba("vectores sin información: identificación al azar (1/n)", () -> {
            Evaluacion.Parametros p = new Evaluacion.Parametros();
            p.n = new int[] {2, 10, 50};
            p.repeticiones = 40;
            p.taus = new double[] {-1.1, 1.1, 0.12};
            Evaluacion.Resultado r = Evaluacion.ejecutar(ruido(200, 10, 3), p);
            double[] tolerancia = {0.10, 0.03, 0.008};
            for (int i = 0; i < r.n.length; i++) {
                double azar = 1.0 / r.n[i];
                cerca(azar, r.media(i, 0, Evaluacion.RANGO1), tolerancia[i], "rango 1 con n=" + r.n[i]);
                // tau = -1.1 acepta todo.
                cerca(azar, r.media(i, 0, Evaluacion.IC), tolerancia[i], "ic");
                cerca(1 - azar, r.media(i, 0, Evaluacion.CONF), tolerancia[i], "confusión");
                cerca(0, r.media(i, 0, Evaluacion.FR), 0, "falso rechazo");
                cerca(1, r.media(i, 0, Evaluacion.FA), 0, "falsa aceptación");
                // tau = 1.1 rechaza todo.
                cerca(1, r.media(i, 1, Evaluacion.FR), 0, "falso rechazo");
                cerca(0, r.media(i, 1, Evaluacion.FA), 0, "falsa aceptación");
                cerca(0.5, r.media(i, 1, Evaluacion.BAL), 0, "balanceada");
            }
            exigir(r.media(2, 2, Evaluacion.FA) > r.media(0, 2, Evaluacion.FA) + 0.3,
                    "con tau fijo la falsa aceptación crece con n");
        });
        prueba("IC + confusión + rechazo = 1; FA baja y FR sube con tau", () -> {
            Evaluacion.Parametros p = new Evaluacion.Parametros();
            p.n = new int[] {5, 20};
            p.repeticiones = 3;
            p.taus = Principal.rango("-0.4:0.6:0.05");
            Evaluacion.Resultado r = Evaluacion.ejecutar(ruido(40, 10, 5), p);
            for (double[][][] porRep : r.valor) {
                for (double[][] porTau : porRep) {
                    for (int t = 0; t < porTau.length; t++) {
                        double[] m = porTau[t];
                        cerca(1, m[Evaluacion.IC] + m[Evaluacion.CONF] + m[Evaluacion.FR], 1e-12, "suma");
                        if (t > 0) {
                            exigir(m[Evaluacion.FA] <= porTau[t - 1][Evaluacion.FA], "FA no sube");
                            exigir(m[Evaluacion.FR] >= porTau[t - 1][Evaluacion.FR], "FR no baja");
                        }
                    }
                }
            }
        });
        prueba("el resultado no depende del número de hilos; cambia con la semilla", () -> {
            Conjunto c = ruido(60, 10, 9);
            Evaluacion.Parametros p = new Evaluacion.Parametros();
            p.n = new int[] {2, 20, 40};
            p.repeticiones = 12;
            p.taus = new double[] {0.1};
            p.hilos = 1;
            Evaluacion.Resultado a = Evaluacion.ejecutar(c, p);
            p.hilos = 8;
            Evaluacion.Resultado b = Evaluacion.ejecutar(c, p);
            exigir(Arrays.deepEquals(a.valor, b.valor), "1 y 8 hilos difieren");
            p.semilla = 2;
            exigir(!Arrays.deepEquals(a.valor, Evaluacion.ejecutar(c, p).valor), "otra semilla da lo mismo");
        });
        prueba("n que no caben se omiten; si no cabe ninguno o k es inválido, error", () -> {
            Evaluacion.Parametros p = new Evaluacion.Parametros();
            p.n = new int[] {2, 15, 16, 100};
            p.repeticiones = 1;
            Evaluacion.Resultado r = Evaluacion.ejecutar(separable(20, 10), p);
            exigir(Arrays.equals(new int[] {2, 15}, r.n), Arrays.toString(r.n));
            exigir(Arrays.equals(new int[] {16, 100}, r.nOmitidos), Arrays.toString(r.nOmitidos));
            p.n = new int[] {50};
            lanza(IllegalArgumentException.class, () -> Evaluacion.ejecutar(separable(20, 10), p));
            p.n = new int[] {2};
            p.k = 2;
            lanza(IllegalArgumentException.class, () -> Evaluacion.ejecutar(separable(20, 10), p));
            p.k = 10;
            lanza(IllegalArgumentException.class, () -> Evaluacion.ejecutar(separable(20, 10), p));
        });
        prueba("barrido de tau", () -> {
            exigir(Arrays.equals(new double[] {0.5, 0.6, 0.7, 0.8}, Principal.rango("0.5:0.8:0.1")), "rango");
            lanza(IllegalArgumentException.class, () -> Principal.rango("1:0:0.1"));
            lanza(IllegalArgumentException.class, () -> Principal.rango("0:1:0"));
        });
    }

    private static void calibracion() {
        prueba("calibración de un caso calculado a mano", () -> {
            Calibracion.Pares p = new Calibracion.Pares(new double[] {0.9, 0.4, 0.8}, new double[] {0.1, 0.5, 0.0});
            Calibracion.Punto q = Calibracion.en(p, 0.45);
            cerca(2.0 / 3, q.tar(), 1e-12, "tar");
            cerca(1.0 / 3, q.far(), 1e-12, "far");
            Calibracion.Resultado r = Calibracion.calibrar(p);
            cerca(8.0 / 9, r.auc(), 1e-12, "auc");
            cerca(0.45, r.eer().tau(), 1e-9, "tau del EER");
            cerca(1.0 / 3, r.eer().error(), 1e-12, "EER");
            cerca(5.0 / 6, r.mejor().exactitud(), 1e-12, "mejor exactitud");
            cerca(0.65, r.far1().tau(), 1e-9, "tau con FAR <= 1 %");
            cerca(2.0 / 3, r.far1().tar(), 1e-12, "tar con FAR <= 1 %");
        });
        prueba("calibración de datos separables: exactitud 100 % y tau en el margen", () -> {
            Calibracion.Pares p = Calibracion.generar(separable(30, 10), 500, 1);
            igual(500, p.mismos().length);
            igual(500, p.distintos().length);
            Calibracion.Resultado r = Calibracion.calibrar(p);
            cerca(1, r.mejor().exactitud(), 0, "exactitud");
            cerca(0.5, r.mejor().tau(), 1e-9, "tau");
            cerca(0, r.eer().error(), 0, "EER");
            cerca(1, r.auc(), 0, "AUC");
        });
        prueba("calibración de vectores sin información: azar", () -> {
            Calibracion.Pares p = Calibracion.generar(ruido(200, 10, 4), 3000, 1);
            igual(3000, p.mismos().length);
            igual(3000, p.distintos().length);
            Calibracion.Resultado r = Calibracion.calibrar(p);
            cerca(0.5, r.mejor().exactitud(), 0.03, "exactitud");
            cerca(0.5, r.eer().error(), 0.03, "EER");
            cerca(0.5, r.auc(), 0.03, "AUC");
        });
        prueba("con pocos datos usa todos los pares posibles, sin repetir", () -> {
            Calibracion.Pares p = Calibracion.generar(ruido(2, 3, 8), 3000, 1);
            igual(6, p.mismos().length);
            igual(9, p.distintos().length);
            igual(6L, Arrays.stream(p.mismos()).distinct().count());
            igual(9L, Arrays.stream(p.distintos()).distinct().count());
            lanza(IllegalArgumentException.class, () -> Calibracion.generar(ruido(5, 1, 8), 10, 1));
        });
    }

    // ---------------------------------------------------------------- cliente del AIController

    private static List<byte[]> recortes(int n) {
        Random azar = new Random(11);
        List<byte[]> r = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            byte[] x = new byte[4096];
            azar.nextBytes(x);
            r.add(x);
        }
        return r;
    }

    /** Plazos holgados: salvo en las pruebas de plazo, una máquina cargada no debe provocar reintentos. */
    private static ClienteIA.Opciones rapidas() {
        ClienteIA.Opciones o = new ClienteIA.Opciones();
        o.plazoMs = 20_000;
        o.conexionMs = 10_000;
        o.pausaFalloMs = 20;
        return o;
    }

    private static void comprobar(List<byte[]> entrada, float[][] v) {
        igual(entrada.size(), v.length);
        for (int i = 0; i < v.length; i++) {
            exigir(Arrays.equals(SimuladorAI.embedding(entrada.get(i)), v[i]), "vector " + i);
        }
    }

    private static final byte[] MODELO = Cable.sha256("emb2".getBytes(StandardCharsets.UTF_8));

    private static void cliente() {
        prueba("el cliente envía y entiende exactamente los bytes de los ejemplos", () -> {
            try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                Throwable[] falla = new Throwable[1];
                Thread servidor = new Thread(() -> {
                    try (Socket c = s.accept()) {
                        DataInputStream in = new DataInputStream(c.getInputStream());
                        byte[] hola = in.readNBytes(Cable.deHex(HEX_AI_HELLO).length);
                        igualBytes(Cable.deHex(HEX_AI_HELLO), hola);
                        c.getOutputStream().write(Cable.deHex(HEX_AI_WELCOME));
                        byte[] esperado = unir(Cable.deHex(HEX_EMBED_SIN_RECORTE), recorteEjemplo());
                        // El ejemplo usa reqId 6; el primero del cliente es 1 (último byte del campo).
                        esperado[12] = 1;
                        igualBytes(esperado, in.readNBytes(esperado.length));
                        byte[] r = embedResultEjemplo();
                        r[12] = 1;
                        c.getOutputStream().write(r);
                        c.getOutputStream().flush();
                        in.read();
                    } catch (Throwable t) {
                        falla[0] = t;
                    }
                });
                servidor.start();
                ClienteIA.Opciones o = rapidas();
                o.idInstancia = 1;
                o.corrida = "demo1";
                try (ClienteIA c = new ClienteIA(List.of("127.0.0.1:" + s.getLocalPort()), o)) {
                    float[][] v = c.embed(MODELO, List.of(recorteEjemplo()));
                    exigir(Arrays.equals(base(0), v[0]), "vector e1");
                }
                servidor.join(3000);
                if (falla[0] != null) throw new AssertionError(falla[0]);
            }
        });
        prueba("lotes de 64 y de 1 recorte, en orden", () -> {
            try (SimuladorAI a = new SimuladorAI("A")) {
                List<byte[]> r = recortes(130);
                try (ClienteIA c = new ClienteIA(List.of(a.direccion()), rapidas())) {
                    comprobar(r, c.embedTodo(MODELO, r, 64, 3));
                    igual(3, a.embeds.get());
                    igual(130, a.recortes.get());
                    comprobar(r.subList(0, 5), c.embedTodo(MODELO, r.subList(0, 5), 1, 2));
                    igual(8, a.embeds.get());
                    igual(new Cable.Saludo(0, "exactitud-n"), a.ultimoSaludo);
                }
            }
        });
        prueba("con dos controllers reparte las peticiones", () -> {
            try (SimuladorAI a = new SimuladorAI("A"); SimuladorAI b = new SimuladorAI("B")) {
                List<byte[]> r = recortes(40);
                try (ClienteIA c = new ClienteIA(List.of(a.direccion(), b.direccion()), rapidas())) {
                    comprobar(r, c.embedTodo(MODELO, r, 4, 2));
                }
                igual(5, a.embeds.get());
                igual(5, b.embeds.get());
            }
        });
        prueba("VERSION_NOT_LOADED: reintenta a los 500 ms", () -> {
            try (SimuladorAI a = new SimuladorAI("A")) {
                a.fallas.sinModelo.set(2);
                List<byte[]> r = recortes(3);
                try (ClienteIA c = new ClienteIA(List.of(a.direccion()), rapidas())) {
                    long t = System.nanoTime();
                    comprobar(r, c.embed(MODELO, r));
                    long ms = (System.nanoTime() - t) / 1_000_000;
                    exigir(ms >= 1000, "tardó " + ms + " ms, debían ser dos esperas de 500");
                    igual(2L, c.contadores.sinModelo.get());
                    igual(0L, c.contadores.fallos.get());
                }
            }
        });
        prueba("un modelo que nunca carga termina en error, no en bucle", () -> {
            try (SimuladorAI a = new SimuladorAI("A")) {
                a.fallas.sinModelo.set(1000);
                ClienteIA.Opciones o = rapidas();
                o.esperaModeloMs = 600;
                try (ClienteIA c = new ClienteIA(List.of(a.direccion()), o)) {
                    lanza(IOException.class, () -> c.embed(MODELO, recortes(1)));
                }
            }
        });
        prueba("BUSY: espera y reintenta sin perder recortes", () -> {
            try (SimuladorAI a = new SimuladorAI("A")) {
                a.fallas.ocupado.set(3);
                List<byte[]> r = recortes(8);
                try (ClienteIA c = new ClienteIA(List.of(a.direccion()), rapidas())) {
                    comprobar(r, c.embedTodo(MODELO, r, 2, 2));
                    igual(3L, c.contadores.ocupado.get());
                    igual(0L, c.contadores.fallos.get());
                }
            }
        });
        failover("ERROR", f -> f.error.set(1000), rapidas());
        ClienteIA.Opciones corto = rapidas();
        corto.plazoMs = 1000;
        failover("plazo vencido", f -> f.silencio.set(1000), corto);
        failover("conexión cortada", f -> f.corte.set(1000), rapidas());
        failover("vector que no es de longitud 1", f -> f.vectorMalo.set(1000), rapidas());
        failover("el controller muere a media corrida", f -> f.caerEnLaEmbed = 3, rapidas());
        prueba("failover: un controller apagado desde el inicio", () -> {
            String apagado;
            try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                apagado = "127.0.0.1:" + s.getLocalPort();
            }
            try (SimuladorAI b = new SimuladorAI("B")) {
                List<byte[]> r = recortes(20);
                try (ClienteIA c = new ClienteIA(List.of(apagado, b.direccion()), rapidas())) {
                    comprobar(r, c.embedTodo(MODELO, r, 4, 2));
                }
            }
            try (ClienteIA c = new ClienteIA(List.of(apagado), rapidas())) {
                lanza(IOException.class, () -> c.embed(MODELO, recortes(1)));
            }
        });
        prueba("una respuesta que llega tarde no se confunde con la siguiente", () -> {
            try (SimuladorAI a = new SimuladorAI("A")) {
                a.fallas.demora.set(1);
                a.fallas.demoraMs = 1500;
                ClienteIA.Opciones o = rapidas();
                o.plazoMs = 1000;
                try (ClienteIA c = new ClienteIA(List.of(a.direccion()), o)) {
                    List<byte[]> r = recortes(4);
                    comprobar(r.subList(0, 2), c.embed(MODELO, r.subList(0, 2)));
                    // Para entonces ya llegó la respuesta demorada del primer intento.
                    Thread.sleep(800);
                    comprobar(r.subList(2, 4), c.embed(MODELO, r.subList(2, 4)));
                    igual(1L, c.contadores.fallos.get());
                }
            }
        });
        prueba("ignora las tramas que no pidió (TRAIN_STATUS, tipos desconocidos)", () -> {
            try (SimuladorAI a = new SimuladorAI("A")) {
                a.fallas.tramasNoPedidas = true;
                List<byte[]> r = recortes(10);
                try (ClienteIA c = new ClienteIA(List.of(a.direccion()), rapidas())) {
                    comprobar(r, c.embedTodo(MODELO, r, 3, 2));
                    igual(0L, c.contadores.fallos.get());
                }
            }
        });
    }

    private interface Averia {
        void aplicar(SimuladorAI.Fallas f);
    }

    private static void failover(String nombre, Averia averia, ClienteIA.Opciones o) {
        prueba("failover al otro controller: " + nombre, () -> {
            try (SimuladorAI a = new SimuladorAI("A"); SimuladorAI b = new SimuladorAI("B")) {
                averia.aplicar(a.fallas);
                List<byte[]> r = recortes(24);
                try (ClienteIA c = new ClienteIA(List.of(a.direccion(), b.direccion()), o)) {
                    comprobar(r, c.embedTodo(MODELO, r, 4, 2));
                    exigir(c.contadores.fallos.get() > 0, "no hubo fallos que superar");
                }
            }
        });
    }

    // ---------------------------------------------------------------- programa completo

    private static int principal(ByteArrayOutputStream salida, String... args) {
        salida.reset();
        PrintStream p = new PrintStream(salida, true, StandardCharsets.UTF_8);
        return Principal.ejecutar(args, p, p);
    }

    private static void completo(Path temporal) {
        prueba("de punta a punta: CUBS -> controllers -> caché -> CSV y resumen", () -> {
            Path cubs = temporal.resolve("limpio.cubs");
            Files.write(cubs, GeneradorSintetico.cubs(24, 10, 0, 5));
            Path salida = temporal.resolve("salida");
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            String modelo = Cable.hex(MODELO);
            try (SimuladorAI a = new SimuladorAI("A"); SimuladorAI b = new SimuladorAI("B")) {
                a.fallas.cargaMs = 300;
                b.fallas.cargaMs = 300;
                String[] args = {"--entrada", cubs.toString(), "--modelo", modelo, "--controller", a.direccion(),
                        "--controller", b.direccion(), "--salida", salida.toString(), "--n", "2,5,10,100",
                        "--repeticiones", "4", "--plazo-ms", "20000"};
                int codigo = principal(log, args);
                igual(0, codigo);
                String texto = log.toString(StandardCharsets.UTF_8);
                exigir(texto.contains("240 embeddings"), texto);
                // Hubo VERSION_NOT_LOADED mientras cargaba, así que se enviaron más recortes que 240.
                exigir(a.recortes.get() + b.recortes.get() > 240, "sin reintentos");
                List<String> filas = Files.readAllLines(salida.resolve("metricas_por_n.csv"));
                igual(4, filas.size());
                List<String> columnas = Arrays.asList(filas.get(0).split(","));
                for (String fila : filas.subList(1, 4)) {
                    String[] x = fila.split(",");
                    cerca(1, Double.parseDouble(x[columnas.indexOf("ic_media")]), 0, "ic");
                    cerca(0, Double.parseDouble(x[columnas.indexOf("falsa_aceptacion_media")]), 0, "fa");
                }
                for (String f : new String[] {"barrido_tau.csv", "repeticiones.csv", "calibracion.csv", "resumen.txt"}) {
                    exigir(Files.size(salida.resolve(f)) > 100, f);
                }
                exigir(log.toString(StandardCharsets.UTF_8).contains("Omitidos por falta de datos: n = 100"), "omitidos");

                // Segunda corrida: todo sale del caché.
                int antes = a.embeds.get() + b.embeds.get();
                String primera = Files.readString(salida.resolve("barrido_tau.csv"));
                igual(0, principal(log, args));
                igual(antes, a.embeds.get() + b.embeds.get());
                igual(primera, Files.readString(salida.resolve("barrido_tau.csv")));
            }
            // Solo con el caché, sin dataset ni controllers.
            Path cache;
            try (Stream<Path> s = Files.list(salida)) {
                cache = s.filter(f -> f.toString().endsWith(".vec")).findFirst().orElseThrow();
            }
            String primera = Files.readString(salida.resolve("barrido_tau.csv"));
            igual(0, principal(log, "--cache", cache.toString(), "--salida", salida.toString(), "--n", "2,5,10,100",
                    "--repeticiones", "4"));
            igual(primera, Files.readString(salida.resolve("barrido_tau.csv")));
            igual(0, principal(log, "--cache", cache.toString(), "--salida", salida.toString(), "--umbral", "0.7",
                    "--k", "3", "--n", "2"));
            exigir(log.toString(StandardCharsets.UTF_8).contains("tau = 0.7000 (indicado con --umbral)"), "umbral");

            // Un caché de otro dataset o de otro modelo no se usa en silencio.
            Path otro = temporal.resolve("otro.cubs");
            Files.write(otro, GeneradorSintetico.cubs(24, 10, 0, 6));
            igual(1, principal(log, "--entrada", otro.toString(), "--cache", cache.toString()));
            igual(1, principal(log, "--cache", cache.toString(), "--modelo", Cable.hex(new byte[32])));
        });
        prueba("mal uso: código 2; falta de controller: código 1", () -> {
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(2, principal(log));
            igual(2, principal(log, "--cache", "x", "--k", "11"));
            igual(2, principal(log, "--cache", "x", "--lote", "65"));
            igual(2, principal(log, "--cache", "x", "--nada", "1"));
            igual(1, principal(log, "--cache", temporal.resolve("no-existe.vec").toString()));
            igual(0, principal(log, "--ayuda"));
        });
    }

    public static void main(String[] args) throws Exception {
        Path temporal = Files.createTempDirectory("exactitud-n-pruebas");
        try {
            System.out.println("Protocolo (interfaces.md §3)");
            protocolo();
            System.out.println("Archivos");
            archivos(temporal);
            System.out.println("Métricas");
            metricas();
            System.out.println("Calibración");
            calibracion();
            System.out.println("Cliente del AIController (contra el simulador)");
            cliente();
            System.out.println("Programa completo");
            completo(temporal);
            System.out.println("Gráficas SVG (Graficas, Grafica, Corrida)");
            PruebasGraficas.correr(temporal);
        } finally {
            try (Stream<Path> s = Files.walk(temporal)) {
                s.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            }
        }
        System.out.println("(medición: " + bien + " bien, " + mal + " fallidas; gráficas: " + PruebasGraficas.bien
                + " bien, " + PruebasGraficas.mal + " fallidas)");
        System.out.println((bien + PruebasGraficas.bien) + " pruebas bien, " + (mal + PruebasGraficas.mal) + " fallidas");
        System.exit(mal + PruebasGraficas.mal == 0 ? 0 : 1);
    }
}
