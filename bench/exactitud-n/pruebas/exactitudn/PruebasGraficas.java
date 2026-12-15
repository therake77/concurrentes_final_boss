package exactitudn;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;

/**
 * Pruebas de {@link Grafica}, {@link Graficas} y {@link Corrida}. Corren dentro de {@link Pruebas}.
 *
 * <p>SINTÉTICO: los datos de estas pruebas son inventados. Los CSV de {@code pruebas/sintetico/} llevan SINTETICO en
 * el nombre y en una cabecera de comentario, y no tienen {@code corrida.properties}: nada de esto puede confundirse
 * con una medición. Las pruebas que necesitan una corrida "de verdad" la producen en una carpeta temporal con la
 * propia herramienta ({@code Principal}) sobre vectores aleatorios, y la borran al terminar.
 */
final class PruebasGraficas {
    private PruebasGraficas() {}

    static int bien;
    static int mal;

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

    private static void cerca(double esperado, double actual, double tolerancia, String que) {
        exigir(Math.abs(esperado - actual) <= tolerancia,
                que + ": esperado " + esperado + " ± " + tolerancia + " y fue " + actual);
    }

    // ---------------------------------------------------------------------------------- ayudas

    /** La carpeta de los CSV sintéticos: relativa al módulo (compilar.sh entra en él) o junto a build/. */
    private static Path sintetico() {
        Path relativa = Path.of("pruebas", "sintetico");
        if (Files.isDirectory(relativa)) return relativa;
        try {
            Path clases = Path.of(PruebasGraficas.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path junto = clases.resolveSibling("pruebas").resolve("sintetico");
            if (Files.isDirectory(junto)) return junto;
        } catch (Exception e) {
            // se cae al error de abajo
        }
        throw new IllegalStateException("no encuentro pruebas/sintetico: correr las pruebas con compilar.sh");
    }

    /**
     * Copia los CSV SINTETICO-{origen}-* a {@code base/nombre} con los nombres que lee el generador. Solo existe en
     * la carpeta temporal de la prueba.
     */
    private static Path preparar(Path base, String nombre, String origen) throws IOException {
        Path dir = base.resolve(nombre);
        Files.createDirectories(dir);
        for (String f : List.of("metricas_por_n", "barrido_tau", "calibracion")) {
            Files.copy(sintetico().resolve("SINTETICO-" + origen + "-" + f + ".csv"), dir.resolve(f + ".csv"));
        }
        return dir;
    }

    private static Document xml(String svg) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(svg.getBytes(StandardCharsets.UTF_8)));
    }

    /** Que el SVG sea XML bien formado, autocontenido y sin nada ejecutable ni remoto. */
    private static void svgLimpio(String svg) throws Exception {
        Document d = xml(svg);
        igual("svg", d.getDocumentElement().getTagName());
        exigir(d.getDocumentElement().getAttribute("viewBox").equals("0 0 1280 720"), "viewBox");
        String sinNamespace = svg.replace("xmlns=\"http://www.w3.org/2000/svg\"", "");
        for (String prohibido : new String[] {"http", "<script", "@import", "font-face", "<image", "href=", "<style"}) {
            exigir(!sinNamespace.contains(prohibido), "el SVG contiene " + prohibido);
        }
    }

    private static String leer(Path f) throws IOException {
        return Files.readString(f, StandardCharsets.UTF_8);
    }

    private static int ejecutarGraficas(ByteArrayOutputStream log, String... args) {
        log.reset();
        PrintStream p = new PrintStream(log, true, StandardCharsets.UTF_8);
        return Graficas.ejecutar(args, p, p);
    }

    private static int ejecutarPrincipal(ByteArrayOutputStream log, String... args) {
        log.reset();
        PrintStream p = new PrintStream(log, true, StandardCharsets.UTF_8);
        return Principal.ejecutar(args, p, p);
    }

    private static String texto(ByteArrayOutputStream log) {
        return log.toString(StandardCharsets.UTF_8);
    }

    /** Embeddings SINTÉTICOS: un centro al azar por identidad más ruido, normalizados. No son caras. */
    private static Vectores vectoresSinteticos(byte[] modelo, long semilla, int identidades, int fotos, int dim) {
        Random azar = new Random(semilla);
        int[] etiquetas = new int[identidades * fotos];
        float[][] v = new float[etiquetas.length][dim];
        int m = 0;
        for (int id = 0; id < identidades; id++) {
            double[] centro = new double[dim];
            for (int j = 0; j < dim; j++) centro[j] = azar.nextGaussian();
            for (int f = 0; f < fotos; f++) {
                double norma = 0;
                double[] x = new double[dim];
                for (int j = 0; j < dim; j++) {
                    x[j] = centro[j] + 0.9 * azar.nextGaussian();
                    norma += x[j] * x[j];
                }
                norma = Math.sqrt(norma);
                for (int j = 0; j < dim; j++) v[m][j] = (float) (x[j] / norma);
                etiquetas[m++] = id;
            }
        }
        byte[] dataset = Cable.sha256("dataset-sintetico-de-prueba".getBytes(StandardCharsets.UTF_8));
        return new Vectores(dataset, modelo, etiquetas, v);
    }

    private static final byte[] MODELO_SINTETICO_1 = Cable.sha256("modelo-sintetico-1".getBytes(StandardCharsets.UTF_8));
    private static final byte[] MODELO_SINTETICO_2 = Cable.sha256("modelo-sintetico-2".getBytes(StandardCharsets.UTF_8));

    /** Una corrida producida por la herramienta real (Principal) sobre vectores sintéticos, en {@code dir}. */
    private static Path corrida(Path base, String nombre, byte[] modelo, String... extra) throws IOException {
        Path dir = base.resolve(nombre);
        Path cache = base.resolve(nombre + ".vec");
        vectoresSinteticos(modelo, 11, 30, 12, 16).guardar(cache);
        List<String> args = new ArrayList<>(List.of("--cache", cache.toString(), "--salida", dir.toString(),
                "--n", "2,5,10", "--repeticiones", "3", "--pares", "200", "--barrido", "-0.2:1:0.1", "--hilos", "2"));
        args.addAll(Arrays.asList(extra));
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        int codigo = ejecutarPrincipal(log, args.toArray(new String[0]));
        igual(0, codigo, texto(log));
        return dir;
    }

    private static void igual(int esperado, int actual, String mensaje) {
        if (esperado != actual) throw new AssertionError("esperado " + esperado + " y fue " + actual + ": " + mensaje);
    }

    private static List<String> columnas(String fila) {
        return Arrays.asList(fila.split(",", -1));
    }

    // ---------------------------------------------------------------------------------- ejes y dibujo

    private static void ejes() {
        prueba("ejes: marcas redondas y máximo que sube hasta la marca", () -> {
            Grafica.Eje e = Grafica.Eje.lineal(0, 100, false, "y");
            igual(Arrays.toString(new double[] {0, 20, 40, 60, 80, 100}), Arrays.toString(e.valores));
            igual(List.of("0", "20", "40", "60", "80", "100"), Arrays.asList(e.textos));
            Grafica.Eje r = Grafica.Eje.lineal(0, 37, true, "y");
            cerca(40, r.max, 1e-9, "máximo redondeado");
            Grafica.Eje f = Grafica.Eje.lineal(0, 0.2, true, "y");
            igual("0.05", f.textos[1]);
            igual("0.00", Grafica.numero(-0.0, 2));
            cerca(0.5, Grafica.Eje.conMarcas(1, 100, true, new double[0], new String[0], "x").fraccion(10), 1e-12, "log");
            cerca(0.25, Grafica.Eje.lineal(0, 100, false, "y").fraccion(25), 1e-12, "lineal");
        });
        prueba("eje n: logarítmico desde una década, lineal si no; marcas sin encimarse", () -> {
            Grafica.Eje a = Graficas.ejeN(new int[] {2, 5, 10, 20, 50, 100, 150}, "auto");
            exigir(a.log, "2..150 debe ser logarítmico");
            igual(List.of("2", "5", "10", "20", "50", "100", "150"), Arrays.asList(a.textos));
            exigir(a.min < 2 && a.max > 150, "margen a los lados");
            exigir(!Graficas.ejeN(new int[] {10, 20, 30, 40, 50}, "auto").log, "10..50 debe ser lineal");
            exigir(Graficas.ejeN(new int[] {10, 20, 30, 40, 50}, "log").log, "forzado a log");
            exigir(!Graficas.ejeN(new int[] {2, 5, 10, 20, 50, 100}, "lineal").log, "forzado a lineal");
            // n muy juntos en escala lineal: se omiten marcas, pero el último n siempre se rotula.
            Grafica.Eje b = Graficas.ejeN(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 1000}, "lineal");
            igual("1000", b.textos[b.textos.length - 1]);
            Grafica.Eje uno = Graficas.ejeN(new int[] {2}, "auto");
            exigir(uno.max > uno.min && uno.valores.length == 1, "un solo n");
            boolean lanzo = false;
            try {
                Graficas.ejeN(new int[] {2}, "cuadrada");
            } catch (IllegalArgumentException e) {
                lanzo = true;
            }
            exigir(lanzo, "escala desconocida");
        });
        prueba("dibujo: las marcas caen donde dicen los ejes (cálculo hecho a mano)", () -> {
            Grafica.Eje x = Grafica.Eje.conMarcas(1, 100, true, new double[] {1, 10, 100}, new String[] {"1", "10", "100"}, "x");
            Grafica.Eje y = Grafica.Eje.lineal(0, 100, false, "y");
            List<Grafica.Punto> p = List.of(new Grafica.Punto(1, 0, Double.NaN, "a"), new Grafica.Punto(10, 50, 5, "b"),
                    new Grafica.Punto(100, 100, Double.NaN, "c"));
            Grafica.Dibujo d = new Grafica.Dibujo("t", List.of("s"), x, y,
                    List.of(new Grafica.Serie("una", p, true, true, true)), List.of("pie"), false, "d");
            String svg = Grafica.svg(d);
            svgLimpio(svg);
            double[] pl = Grafica.plano(d);
            cerca(120, pl[0], 0, "izquierda");
            cerca(1240, pl[2], 0, "derecha");
            exigir(pl[1] > 90 && pl[3] < 700 && pl[3] - pl[1] > 300, "el área de datos tiene tamaño: " + Arrays.toString(pl));
            Matcher m = Pattern.compile("<circle cx=\"([0-9.]+)\" cy=\"([0-9.]+)\" r=\"6.5\"").matcher(svg);
            double[][] esperado = {{pl[0], pl[3]}, {(pl[0] + pl[2]) / 2, (pl[1] + pl[3]) / 2}, {pl[2], pl[1]}};
            for (double[] e : esperado) {
                exigir(m.find(), "falta una marca");
                cerca(e[0], Double.parseDouble(m.group(1)), 0.06, "cx");
                cerca(e[1], Double.parseDouble(m.group(2)), 0.06, "cy");
            }
            exigir(!svg.contains("DEMO"), "sin demo no debe decir DEMO");
            exigir(svg.contains("<title>b</title>"), "tooltip del punto");
            exigir(svg.contains("fill=\"#ffffff\"") && svg.contains("<rect width=\"1280\" height=\"720\""), "fondo blanco explícito");
        });
        prueba("colores validados, a lo más 6 series, texto escapado", () -> {
            igual("#0072B2,#D55E00,#009E73,#6a4ce2,#b0306a,#8c6a00", String.join(",", Grafica.COLORES));
            igual(6, Grafica.MAX_SERIES);
            Grafica.Eje x = Grafica.Eje.lineal(0, 10, false, "x");
            Grafica.Eje y = Grafica.Eje.lineal(0, 10, false, "y");
            List<Grafica.Serie> siete = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                siete.add(new Grafica.Serie("s" + i, List.of(new Grafica.Punto(1, i, Double.NaN, null)), false, true, false));
            }
            boolean lanzo = false;
            try {
                Grafica.svg(new Grafica.Dibujo("t", List.of("s"), x, y, siete, List.of("p"), false, "d"));
            } catch (IllegalArgumentException e) {
                lanzo = true;
            }
            exigir(lanzo, "7 series deben rechazarse");
            String raro = "a<b & \"c\" 'd'\u0001";
            String svg = Grafica.svg(new Grafica.Dibujo(raro, List.of(raro), x, y,
                    List.of(new Grafica.Serie(raro, List.of(new Grafica.Punto(1, 1, Double.NaN, raro)), false, true, false),
                            new Grafica.Serie("otra", List.of(new Grafica.Punto(2, 2, Double.NaN, raro)), false, true, false)),
                    List.of(raro), false, raro));
            xml(svg);
            exigir(svg.contains("a&lt;b &amp; &quot;c&quot;"), "escape");
        });
    }

    // ---------------------------------------------------------------------------------- CSV y tablas

    private static void csv(Path temporal) {
        prueba("CSV: comentarios # se ignoran y los errores dicen archivo, línea y columna", () -> {
            Path f = temporal.resolve("t.csv");
            Files.writeString(f, "# SINTETICO\n\na,b\n1,2.5\n3,4\n");
            Graficas.Tabla t = Graficas.Tabla.leer(f);
            igual(List.of("a", "b"), t.columnas);
            igual(2, t.filas.size());
            cerca(2.5, t.filas.get(0)[t.col("b")], 0, "valor");
            exigir(t.marcaSintetica(), "la marca SINTETICO de la cabecera se detecta");
            Files.writeString(f, "a,b\n1,2\n3,x\n");
            try {
                Graficas.Tabla.leer(f);
                throw new AssertionError("debía fallar");
            } catch (IllegalArgumentException e) {
                exigir(e.getMessage().contains("t.csv") && e.getMessage().contains("línea 3")
                        && e.getMessage().contains("columna b"), e.getMessage());
            }
            Files.writeString(f, "a,b\n1\n");
            try {
                Graficas.Tabla.leer(f);
                throw new AssertionError("debía fallar");
            } catch (IllegalArgumentException e) {
                exigir(e.getMessage().contains("1 columnas"), e.getMessage());
            }
            Files.writeString(f, "a,b\n1,NaN\n");
            try {
                Graficas.Tabla.leer(f);
                throw new AssertionError("debía fallar");
            } catch (IllegalArgumentException e) {
                exigir(e.getMessage().contains("no finito"), e.getMessage());
            }
        });
        prueba("mejor tau por n: el de mayor balanceada, el primero si empatan (igual que el resumen)", () -> {
            double[] med = new double[Evaluacion.METRICAS];
            double[] des = new double[Evaluacion.METRICAS];
            List<Graficas.Fila> barrido = new ArrayList<>();
            double[] bal = {0.5, 0.9, 0.9, 0.7};
            for (int i = 0; i < bal.length; i++) {
                double[] mm = med.clone();
                mm[Evaluacion.BAL] = bal[i];
                barrido.add(new Graficas.Fila(5, 5, 0.1 * (i + 1), 3, Double.NaN, Double.NaN, mm, des));
            }
            Graficas.Medicion m = new Graficas.Medicion(Path.of("x"), "x", null, barrido, barrido, null);
            cerca(0.2, m.mejorTau(5).tau(), 1e-12, "mejor tau");
            exigir(m.mejorTau(7) == null, "un n que no está en el barrido");
            // Etiqueta con coma y comillas: va entre comillas en el CSV.
            Graficas.Medicion con = new Graficas.Medicion(Path.of("x"), "emb, \"v1\"", null, barrido, barrido,
                    List.of(new double[] {0.3, 0.9, 0.1, 0.9}));
            String fila = Graficas.verificacion(List.of(con), true).split("\n")[2];
            exigir(fila.startsWith("\"emb, \"\"v1\"\"\","), fila);
        });
    }

    private static void sinteticos(Path temporal) {
        prueba("datos sintéticos con --demo: SVG bien formado, sellado DEMO y archivos DEMO-*", () -> {
            Path a = preparar(temporal, "demo-a", "A");
            List<String> avisos = new ArrayList<>();
            List<Path> escritos = Graficas.generar(List.of(a), List.of(), null, true, "auto", avisos);
            igual(5, escritos.size());
            for (Path p : escritos) {
                exigir(p.getFileName().toString().startsWith("DEMO-"), "nombre sin DEMO: " + p);
                exigir(p.getParent().equals(a.resolve("graficas")), "carpeta por defecto: " + p);
            }
            exigir(!Files.exists(a.resolve("graficas").resolve("exactitud_vs_n.svg")), "no debe existir la versión sin DEMO");
            for (String f : List.of("exactitud_vs_n", "errores_vs_n", "roc")) {
                String svg = leer(a.resolve("graficas").resolve("DEMO-" + f + ".svg"));
                svgLimpio(svg);
                Document d = xml(svg);
                exigir(d.getElementsByTagName("title").item(0).getTextContent().startsWith("DEMO · "), "title " + f);
                exigir(svg.contains("DATOS SINTÉTICOS") && svg.contains("NO ES UN RESULTADO"), "franja " + f);
                exigir(svg.contains("fill-opacity=\"0.14\""), "marca de agua " + f);
                exigir(svg.contains("sin verificar"), "pie " + f);
            }
            String tabla = leer(a.resolve("graficas").resolve("DEMO-tabla_informe.csv"));
            exigir(tabla.startsWith("# DEMO"), "cabecera DEMO de la tabla");
            exigir(leer(a.resolve("graficas").resolve("DEMO-verificacion.csv")).startsWith("# DEMO"), "cabecera DEMO");
        });
        prueba("sin corrida.properties se niega, no escribe nada y dice cómo probar (--demo)", () -> {
            Path a = preparar(temporal, "sin-meta", "A");
            try {
                Graficas.generar(List.of(a), List.of(), null, false, "auto", new ArrayList<>());
                throw new AssertionError("debía rechazarse");
            } catch (IllegalArgumentException e) {
                exigir(e.getMessage().contains("corrida.properties") && e.getMessage().contains("--demo"), e.getMessage());
            }
            exigir(!Files.exists(a.resolve("graficas")), "no debe crear nada");
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(1, ejecutarGraficas(log, a.toString()), texto(log));
            // Una corrida.properties escrita a mano, sin los SHA-256 de los CSV, tampoco sirve.
            Files.writeString(a.resolve("corrida.properties"), "formato=exactitudn-corrida-1\n"
                    + "dataset_sha256=" + "a".repeat(64) + "\nmodelo_sha256=" + "b".repeat(64)
                    + "\ntau=0.35\nk=5\nrepeticiones=30\nn=2,5,10,20,50,100\nfecha_utc=2026-12-14T00:00:00Z\n");
            igual(1, ejecutarGraficas(log, a.toString()), texto(log));
            exigir(texto(log).contains("no declara el SHA-256"), texto(log));
            exigir(!Files.exists(a.resolve("graficas")), "no debe crear nada");
        });
        prueba("los números del gráfico son los del CSV; la tabla en por ciento", () -> {
            Path a = preparar(temporal, "valores", "A");
            Graficas.Medicion m = Graficas.Medicion.leer(a, "A", true, new ArrayList<>());
            Grafica.Dibujo d = Graficas.exactitudVsN(m, "auto", true);
            igual(4, d.series().size());
            // Primera fila de SINTETICO-A-metricas_por_n.csv: n = 2, ic = 0.974082 ± 0.008767.
            Grafica.Punto p = d.series().get(0).puntos().get(0);
            cerca(2, p.x(), 0, "n");
            cerca(97.4082, p.y(), 1e-9, "ic");
            cerca(0.8767, p.err(), 1e-9, "desv");
            exigir(p.ayuda().contains("n = 2: 97.4 % ± 0.9 (30 repeticiones)"), p.ayuda());
            exigir(d.x().log, "2..100 en escala logarítmica");
            String tabla = leer(Graficas.generar(List.of(a), List.of(), null, true, "auto", new ArrayList<>()).stream()
                    .filter(f -> f.getFileName().toString().equals("DEMO-tabla_informe.csv")).findFirst().orElseThrow());
            List<String> filas = new ArrayList<>(Arrays.asList(tabla.split("\n")));
            igual("# DEMO", filas.remove(0).substring(0, 6));
            igual(7, filas.size());
            List<String> cab = columnas(filas.get(0));
            List<String> primera = columnas(filas.get(1));
            igual(cab.size(), primera.size());
            igual("2", primera.get(cab.indexOf("n")));
            igual("97.41", primera.get(cab.indexOf("ic_pct")));
            igual("0.88", primera.get(cab.indexOf("ic_desv_pct")));
            igual("0.3500", primera.get(cab.indexOf("tau")));
            exigir(Double.parseDouble(primera.get(cab.indexOf("mejor_tau"))) >= -0.2, "mejor tau");
        });
        prueba("verificacion.csv en --demo: sale del barrido y no llena lo que no puede saber", () -> {
            Path a = preparar(temporal, "verif-demo", "A");
            Graficas.generar(List.of(a), List.of("modelo-uno"), null, true, "auto", new ArrayList<>());
            List<String> lineas = Arrays.asList(leer(a.resolve("graficas").resolve("DEMO-verificacion.csv")).split("\n"));
            igual(3, lineas.size());
            List<String> cab = columnas(lineas.get(1));
            igual(15, cab.size());
            igual(15, columnas(lineas.get(2)).size());
            igual("modelo-uno", columnas(lineas.get(2)).get(0));
            // Mejor exactitud del SINTETICO-A-calibracion.csv: la máxima de su cuarta columna.
            double mejor = 0;
            for (String l : Files.readAllLines(sintetico().resolve("SINTETICO-A-calibracion.csv"))) {
                if (l.startsWith("#") || l.startsWith("tau")) continue;
                mejor = Math.max(mejor, Double.parseDouble(l.split(",")[3]));
            }
            String esperado = String.format(java.util.Locale.ROOT, "%.2f", 100 * mejor);
            igual(esperado, columnas(lineas.get(2)).get(cab.indexOf("exactitud_verificacion_pct")));
            igual("", columnas(lineas.get(2)).get(cab.indexOf("modelo_sha256")));
        });
        prueba("varias corridas sintéticas (--demo): comparaciones sin sello perdido, etiquetas en la leyenda", () -> {
            Path a = preparar(temporal, "cmp-a", "A");
            Path b = preparar(temporal, "cmp-b", "B");
            Path salida = temporal.resolve("cmp-salida");
            List<Path> f = Graficas.generar(List.of(a, b), List.of("A & <uno>", "B"), salida, true, "auto", new ArrayList<>());
            for (String esperado : List.of("DEMO-comparacion_balanceada_vs_n.svg", "DEMO-comparacion_ic_vs_n.svg",
                    "DEMO-comparacion_roc.svg", "DEMO-verificacion_d32.csv")) {
                exigir(Files.exists(salida.resolve(esperado)), "falta " + esperado);
                exigir(f.contains(salida.resolve(esperado)), "no figura en la lista: " + esperado);
            }
            String svg = leer(salida.resolve("DEMO-comparacion_balanceada_vs_n.svg"));
            svgLimpio(svg);
            exigir(svg.contains("A &amp; &lt;uno&gt; (tau = 0.35)") && svg.contains("B (tau = 0.30)"), "leyenda");
            exigir(svg.contains("DEMO"), "sello");
            svgLimpio(leer(salida.resolve("DEMO-comparacion_roc.svg")));
            igual(4, leer(salida.resolve("DEMO-verificacion_d32.csv")).split("\n").length);
            exigir(Files.exists(a.resolve("graficas").resolve("DEMO-exactitud_vs_n.svg")), "figuras propias de la corrida A");
            // Sin --salida con varias carpetas, y con más de 6, se rechaza.
            for (List<Path> carpetas : List.of(List.of(a, b), Collections.nCopies(7, a))) {
                try {
                    Graficas.generar(carpetas, List.of(), carpetas.size() == 2 ? null : salida, true, "auto", new ArrayList<>());
                    throw new AssertionError("debía rechazarse");
                } catch (IllegalArgumentException e) {
                    exigir(e.getMessage().contains("--salida") || e.getMessage().contains("como máximo"), e.getMessage());
                }
            }
        });
    }

    // ---------------------------------------------------------------------------------- corrida real (de la herramienta)

    private static void corridas(Path temporal) {
        prueba("Principal --graficas: corrida.properties, SVG sin DEMO con la procedencia al pie, y XML bien formado", () -> {
            Path dir = corrida(temporal, "real-1", MODELO_SINTETICO_1, "--graficas");
            Corrida c = Corrida.leer(dir);
            igual(Cable.hex(Cable.sha256("dataset-sintetico-de-prueba".getBytes(StandardCharsets.UTF_8))), c.texto("dataset_sha256"));
            igual(Cable.hex(MODELO_SINTETICO_1), c.texto("modelo_sha256"));
            igual("cache", c.texto("vectores_origen"));
            igual(5, c.entero("k"));
            igual(3, c.entero("repeticiones"));
            igual(Arrays.toString(new int[] {2, 5, 10}), Arrays.toString(c.lista("n")));
            igual(200, c.entero("calibracion.pares_mismos"));
            for (String a : List.of("metricas_por_n.csv", "barrido_tau.csv", "repeticiones.csv", "calibracion.csv", "resumen.txt")) {
                igual(Cable.hex(Cable.sha256(Files.readAllBytes(dir.resolve(a)))), c.texto("sha256." + a));
            }
            Path g = dir.resolve("graficas");
            for (String f : List.of("exactitud_vs_n.svg", "errores_vs_n.svg", "roc.svg", "tabla_informe.csv", "verificacion.csv")) {
                exigir(Files.isRegularFile(g.resolve(f)), "falta " + f);
            }
            exigir(!Files.exists(g.resolve("DEMO-exactitud_vs_n.svg")), "una corrida real no se sella");
            for (String f : List.of("exactitud_vs_n", "errores_vs_n", "roc")) {
                String svg = leer(g.resolve(f + ".svg"));
                svgLimpio(svg);
                exigir(!svg.contains("DEMO"), "no debe decir DEMO: " + f);
                exigir(svg.contains("dataset " + c.texto("dataset_sha256").substring(0, 12))
                        && svg.contains("modelo " + c.texto("modelo_sha256").substring(0, 12)), "procedencia al pie en " + f);
            }
            exigir(leer(g.resolve("exactitud_vs_n.svg")).contains("calibrado con pares de estos mismos datos"), "origen del tau");
            String tabla = leer(g.resolve("tabla_informe.csv"));
            exigir(!tabla.startsWith("#"), "la tabla de una corrida real no lleva cabecera DEMO");
            igual(4, tabla.split("\n").length);
        });
        prueba("verificacion.csv de una corrida real coincide con la calibración recalculada aparte", () -> {
            Path dir = corrida(temporal, "real-2", MODELO_SINTETICO_1, "--graficas");
            Vectores v = vectoresSinteticos(MODELO_SINTETICO_1, 11, 30, 12, 16);
            Conjunto c = Conjunto.de(v.etiquetas(), v.v());
            Calibracion.Pares pares = Calibracion.generar(c, 200, Evaluacion.mezclar(1, -1));
            Calibracion.Resultado cal = Calibracion.calibrar(pares);
            List<String> filas = Arrays.asList(leer(dir.resolve("graficas").resolve("verificacion.csv")).split("\n"));
            List<String> cab = columnas(filas.get(0));
            List<String> fila = columnas(filas.get(1));
            igual(cab.size(), fila.size());
            igual(String.format(java.util.Locale.ROOT, "%.2f", 100 * cal.mejor().exactitud()),
                    fila.get(cab.indexOf("exactitud_verificacion_pct")));
            igual(String.format(java.util.Locale.ROOT, "%.4f", cal.auc()), fila.get(cab.indexOf("auc")));
            igual(String.format(java.util.Locale.ROOT, "%.2f", 100 * cal.eer().error()), fila.get(cab.indexOf("eer_pct")));
            Calibracion.Punto enTau = Calibracion.en(pares, cal.mejor().tau());
            igual(String.format(java.util.Locale.ROOT, "%.2f", 100 * enTau.exactitud()),
                    fila.get(cab.indexOf("exactitud_en_tau_usado_pct")));
            igual(Cable.hex(MODELO_SINTETICO_1), fila.get(cab.indexOf("modelo_sha256")));
            igual("200", fila.get(cab.indexOf("pares_mismos")));
        });
        prueba("un CSV cambiado a mano, o sin corrida.properties, ya no se dibuja; --demo lo dibuja sellado", () -> {
            Path dir = corrida(temporal, "real-3", MODELO_SINTETICO_1);
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(0, ejecutarGraficas(log, dir.toString()), texto(log));
            // Cambio de un solo dígito.
            Path barrido = dir.resolve("barrido_tau.csv");
            String original = leer(barrido);
            Files.writeString(barrido, original.replaceFirst("\n2,5,", "\n2,6,"));
            igual(1, ejecutarGraficas(log, dir.toString(), "--salida", temporal.resolve("rechazo").toString()), texto(log));
            exigir(texto(log).contains("barrido_tau.csv") && texto(log).contains("SHA-256"), texto(log));
            exigir(!Files.exists(temporal.resolve("rechazo")), "no debe escribir nada");
            igual(0, ejecutarGraficas(log, dir.toString(), "--demo", "--salida", temporal.resolve("sellado").toString()), texto(log));
            exigir(Files.exists(temporal.resolve("sellado").resolve("DEMO-exactitud_vs_n.svg")), "con --demo sale sellado");
            exigir(!Files.exists(temporal.resolve("sellado").resolve("exactitud_vs_n.svg")), "y nunca con el nombre de una real");
            Files.writeString(barrido, original);
            igual(0, ejecutarGraficas(log, dir.toString(), "--salida", temporal.resolve("restaurado").toString()), texto(log));
            Files.delete(dir.resolve("corrida.properties"));
            igual(1, ejecutarGraficas(log, dir.toString()), texto(log));
            exigir(texto(log).contains("corrida.properties"), texto(log));
        });
        prueba("aunque se falsee el SHA-256, un CSV que se declara SINTETICO no se dibuja sin --demo", () -> {
            Path dir = corrida(temporal, "real-4", MODELO_SINTETICO_1);
            Path pn = dir.resolve("metricas_por_n.csv");
            Files.writeString(pn, "# SINTETICO: inventado\n" + leer(pn));
            Path meta = dir.resolve("corrida.properties");
            String viejo = "sha256.metricas_por_n.csv=";
            String texto = leer(meta);
            int i = texto.indexOf(viejo) + viejo.length();
            String nuevo = texto.substring(0, i) + Cable.hex(Cable.sha256(Files.readAllBytes(pn))) + texto.substring(i + 64);
            Files.writeString(meta, nuevo);
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(1, ejecutarGraficas(log, dir.toString()), texto(log));
            exigir(texto(log).contains("SINTÉTICO"), texto(log));
        });
        prueba("el modelo de los ejemplos (SHA-256 de emb2) solo se dibuja con --demo, también con Principal --graficas", () -> {
            byte[] ejemplo = Cable.deHex("ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca5");
            Path dir = corrida(temporal, "real-5", ejemplo);
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(1, ejecutarGraficas(log, dir.toString()), texto(log));
            exigir(texto(log).contains("ejemplos") && texto(log).contains("--demo"), texto(log));
            igual(0, ejecutarGraficas(log, dir.toString(), "--demo"), texto(log));
            // Con --graficas: la medición queda escrita, pero el comando falla y no hay figuras sin sello.
            Path cache = temporal.resolve("real-6.vec");
            vectoresSinteticos(ejemplo, 11, 30, 12, 16).guardar(cache);
            Path dir6 = temporal.resolve("real-6");
            igual(1, ejecutarPrincipal(log, "--cache", cache.toString(), "--salida", dir6.toString(), "--n", "2",
                    "--repeticiones", "2", "--pares", "100", "--graficas"), texto(log));
            exigir(Files.exists(dir6.resolve("corrida.properties")), "los CSV y los metadatos sí se escriben");
            exigir(!Files.exists(dir6.resolve("graficas")), "pero no hay figuras");
        });
        prueba("dos corridas reales con modelos distintos: comparación con la procedencia de cada una", () -> {
            Path a = corrida(temporal, "real-7a", MODELO_SINTETICO_1);
            Path b = corrida(temporal, "real-7b", MODELO_SINTETICO_2);
            Path salida = temporal.resolve("real-7-cmp");
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(0, ejecutarGraficas(log, a.toString(), b.toString(), "--etiqueta", "emb-v1", "--etiqueta", "emb-mini",
                    "--salida", salida.toString()), texto(log));
            String svg = leer(salida.resolve("comparacion_balanceada_vs_n.svg"));
            svgLimpio(svg);
            exigir(!svg.contains("DEMO"), "sin sello");
            exigir(svg.contains("emb-v1 (tau") && svg.contains("emb-mini (tau"), "etiquetas");
            exigir(svg.contains("emb-v1: corrida") && svg.contains("modelo " + Cable.hex(MODELO_SINTETICO_2).substring(0, 12)),
                    "procedencia de cada corrida");
            List<String> filas = Arrays.asList(leer(salida.resolve("verificacion_d32.csv")).split("\n"));
            igual(3, filas.size());
            exigir(filas.get(1).startsWith("emb-v1," + Cable.hex(MODELO_SINTETICO_1) + ","), filas.get(1));
            exigir(filas.get(2).startsWith("emb-mini," + Cable.hex(MODELO_SINTETICO_2) + ","), filas.get(2));
            // Si una de las dos corridas fue alterada, no se compara ninguna.
            Files.writeString(b.resolve("metricas_por_n.csv"), leer(b.resolve("metricas_por_n.csv")) + "\n");
            Path otra = temporal.resolve("real-7-cmp2");
            igual(1, ejecutarGraficas(log, a.toString(), b.toString(), "--salida", otra.toString()), texto(log));
            exigir(!Files.exists(otra), "no escribe nada");
        });
        prueba("una sola n y una sola repetición (la corrida corta de D-32) también se dibuja", () -> {
            Path dir = temporal.resolve("real-8");
            Path cache = temporal.resolve("real-8.vec");
            vectoresSinteticos(MODELO_SINTETICO_1, 11, 30, 12, 16).guardar(cache);
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(0, ejecutarPrincipal(log, "--cache", cache.toString(), "--salida", dir.toString(), "--n", "2",
                    "--repeticiones", "1", "--pares", "100", "--graficas"), texto(log));
            for (String f : List.of("exactitud_vs_n.svg", "errores_vs_n.svg", "roc.svg")) {
                svgLimpio(leer(dir.resolve("graficas").resolve(f)));
            }
            igual(2, leer(dir.resolve("graficas").resolve("tabla_informe.csv")).split("\n").length);
        });
    }

    private static void linea() {
        prueba("línea de órdenes de Graficas: --ayuda 0, mal uso 2, rechazo 1", () -> {
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            igual(0, ejecutarGraficas(log, "--ayuda"), texto(log));
            exigir(texto(log).contains("--demo") && texto(log).contains("corrida.properties"), "la ayuda explica la salvaguarda");
            igual(2, ejecutarGraficas(log), texto(log));
            igual(2, ejecutarGraficas(log, "--nada", "x"), texto(log));
            igual(2, ejecutarGraficas(log, "carpeta", "--salida"), texto(log));
            igual(1, ejecutarGraficas(log, "no-existe"), texto(log));
            exigir(Principal.AYUDA.contains("--graficas") && Principal.AYUDA.contains("corrida.properties"), "ayuda de Principal");
        });
    }

    /** Corre estas pruebas; los contadores quedan en {@link #bien} y {@link #mal}. */
    static void correr(Path temporal) throws IOException {
        Path mio = Files.createTempDirectory(temporal, "graficas");
        System.out.println("Ejes y dibujo");
        ejes();
        System.out.println("CSV y tablas");
        csv(mio);
        System.out.println("Datos sintéticos (--demo)");
        sinteticos(mio);
        System.out.println("Corridas producidas por la herramienta sobre vectores sintéticos");
        corridas(mio);
        System.out.println("Línea de órdenes");
        linea();
        try (Stream<Path> s = Files.walk(mio)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
        }
    }
}
