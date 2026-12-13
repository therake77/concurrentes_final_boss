package consenso;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Líneas de código por algoritmo respecto de VR (métrica de D-20: costo de implementación).
 *
 * <p>Cuenta, por algoritmo, los {@code .java} del paquete del motor ({@code vr/}, {@code tendermint/},
 * {@code narwhal/}, {@code hotstuff/}) y su archivo de tipos de trama de {@code wire/} si existe
 * ({@code VrType}, {@code TendermintType}, {@code NarwhalType}, {@code HotStuffType}). NO cuenta el núcleo común
 * (nodo, WAL, máquina de estados, red) ni las pruebas. "Línea de código" = línea con algo que no sea blanco ni
 * comentario ({@code //}, {@code /* … *&#47;} y Javadoc).
 *
 * <p>Uso: {@code java -cp build consenso.LineasCodigo [--fuente <carpeta mainserver>] [--csv <archivo>]}.
 * Funciones puras salvo la lectura de archivos; sin hilos.
 */
public final class LineasCodigo {
    private LineasCodigo() {}

    /** Algoritmo, paquete y archivo de tipos de trama. */
    private static final String[][] ALGORITMOS = {
        {"vr", "vr", "VrType"},
        {"tendermint", "tendermint", "TendermintType"},
        {"narwhal", "narwhal", "NarwhalType"},
        {"hotstuff", "hotstuff", "HotStuffType"},
    };

    public record Cuenta(String algoritmo, int archivos, int codigo, int total) {}

    /**
     * Cuenta las líneas de código de un fuente Java: sin blancos, sin comentarios de línea ni de bloque. Respeta
     * cadenas y caracteres literales (un {@code "//"} dentro de una cadena no es un comentario).
     */
    public static int contar(String fuente) {
        int n = 0;
        boolean bloque = false;
        boolean bloqueTexto = false;
        for (String linea : fuente.split("\r?\n", -1)) {
            boolean codigo = false;
            int i = 0;
            int len = linea.length();
            if (bloqueTexto && !linea.contains("\"\"\"")) {
                n++; // dentro de un bloque de texto: es código
                continue;
            }
            while (i < len) {
                char c = linea.charAt(i);
                if (bloque) {
                    if (c == '*' && i + 1 < len && linea.charAt(i + 1) == '/') {
                        bloque = false;
                        i += 2;
                    } else {
                        i++;
                    }
                    continue;
                }
                if (c == '/' && i + 1 < len && linea.charAt(i + 1) == '/') break;
                if (c == '/' && i + 1 < len && linea.charAt(i + 1) == '*') {
                    bloque = true;
                    i += 2;
                    continue;
                }
                if (c == '"') {
                    if (linea.startsWith("\"\"\"", i)) {
                        bloqueTexto = !bloqueTexto;
                        codigo = true;
                        i += 3;
                        continue;
                    }
                    codigo = true;
                    i++;
                    while (i < len && linea.charAt(i) != '"') {
                        if (linea.charAt(i) == '\\') i++;
                        i++;
                    }
                    i++;
                    continue;
                }
                if (c == '\'') {
                    codigo = true;
                    i++;
                    while (i < len && linea.charAt(i) != '\'') {
                        if (linea.charAt(i) == '\\') i++;
                        i++;
                    }
                    i++;
                    continue;
                }
                if (!Character.isWhitespace(c)) codigo = true;
                i++;
            }
            if (codigo) n++;
        }
        return n;
    }

    /** Líneas de todos los {@code .java} de una carpeta (recursivo) y su cantidad de archivos. */
    private static int[] carpeta(Path dir) throws IOException {
        int archivos = 0;
        int codigo = 0;
        int total = 0;
        if (!Files.isDirectory(dir)) return new int[] {0, 0, 0};
        List<Path> v = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir)) {
            s.filter(f -> f.toString().endsWith(".java")).forEach(v::add);
        }
        for (Path f : v) {
            String t = Files.readString(f, StandardCharsets.UTF_8);
            archivos++;
            codigo += contar(t);
            total += t.split("\r?\n", -1).length;
        }
        return new int[] {archivos, codigo, total};
    }

    /** Cuenta los cuatro algoritmos. Los que no existen todavía dan 0 archivos. */
    public static List<Cuenta> contarTodo(Path fuenteMainserver) throws IOException {
        List<Cuenta> r = new ArrayList<>();
        for (String[] a : ALGORITMOS) {
            int[] c = carpeta(fuenteMainserver.resolve(a[1]));
            Path tipos = fuenteMainserver.resolve("wire").resolve(a[2] + ".java");
            int arch = c[0];
            int cod = c[1];
            int tot = c[2];
            if (Files.isRegularFile(tipos)) {
                String t = Files.readString(tipos, StandardCharsets.UTF_8);
                arch++;
                cod += contar(t);
                tot += t.split("\r?\n", -1).length;
            }
            r.add(new Cuenta(a[0], arch, cod, tot));
        }
        return r;
    }

    /** Razón respecto de VR; NaN si no hay código del algoritmo o de VR. */
    public static double razon(Cuenta c, Cuenta vr) {
        if (c.codigo() == 0 || vr.codigo() == 0) return Double.NaN;
        return (double) c.codigo() / vr.codigo();
    }

    public static String tabla(List<Cuenta> v) {
        Cuenta vr = v.get(0);
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "%-12s %9s %14s %14s %10s%n", "algoritmo", "archivos", "lineas_codigo",
                "lineas_totales", "vs_VR"));
        for (Cuenta c : v) {
            double r = razon(c, vr);
            b.append(String.format(Locale.ROOT, "%-12s %9d %14d %14d %10s%n", c.algoritmo(), c.archivos(), c.codigo(),
                    c.total(), c.codigo() == 0 ? "n/d" : Estadisticas.num(r, 2) + "x"));
        }
        return b.toString();
    }

    public static String csv(List<Cuenta> v) {
        Cuenta vr = v.get(0);
        StringBuilder b = new StringBuilder("algoritmo,archivos,lineas_codigo,lineas_totales,razon_vs_vr\n");
        for (Cuenta c : v) {
            b.append(c.algoritmo()).append(',').append(c.archivos()).append(',').append(c.codigo()).append(',')
                    .append(c.total()).append(',').append(Estadisticas.num(razon(c, vr), 3)).append('\n');
        }
        return b.toString();
    }

    public static void main(String[] args) throws IOException {
        Path fuente = Paths.get("..", "..", "mainserver-java", "src", "main", "java", "mainserver");
        String csv = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--fuente") && i + 1 < args.length) fuente = Paths.get(args[++i]);
            else if (args[i].equals("--csv") && i + 1 < args.length) csv = args[++i];
            else {
                System.err.println("uso: LineasCodigo [--fuente <carpeta mainserver>] [--csv <archivo>]");
                System.exit(2);
            }
        }
        if (!Files.isDirectory(fuente)) {
            System.err.println("no existe " + fuente.toAbsolutePath().normalize() + " (usa --fuente)");
            System.exit(2);
        }
        List<Cuenta> v = contarTodo(fuente);
        System.out.print(tabla(v));
        if (csv != null) {
            Path f = Paths.get(csv);
            Path dir = f.toAbsolutePath().getParent();
            if (dir != null) Files.createDirectories(dir);
            Files.writeString(f, csv(v), StandardCharsets.UTF_8);
            System.out.println("escrito " + f);
        }
    }
}
