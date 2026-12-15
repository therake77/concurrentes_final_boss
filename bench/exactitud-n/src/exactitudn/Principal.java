package exactitudn;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Línea de órdenes de la medición de exactitud contra n. */
public final class Principal {
    private Principal() {}

    static final String AYUDA = """
            Exactitud contra n (tamaño de la galería).

            Uso: java -cp build exactitudn.Principal [opciones]

            Vectores (una de dos):
              --entrada <cubs>          dataset CUBS v1 de embeddings 64x64 (etiqueta = identidad)
              --controller host:puerto  AIController (repetir la opción para el segundo)
              --modelo <sha256 hex>     modelo de embeddings a pedir
              --modelo-archivo <cubw>   o bien el archivo de pesos: se usa su SHA-256
            o bien
              --cache <archivo>         vectores ya calculados (no hace falta controller)
              Los vectores calculados se guardan en --cache (por defecto, dentro de --salida) y se
              reutilizan en la siguiente corrida.
              --recalcular              ignorar el caché y pedirlos de nuevo
              --solo-vectores           calcular y guardar los vectores, sin evaluar

            Peticiones:
              --lote 16                 recortes por EMBED (1 a 64)
              --en-vuelo 2              lotes pedidos a la vez
              --plazo-ms 1000           plazo de cada EMBED
              --espera-modelo-ms 60000  cuánto insistir ante VERSION_NOT_LOADED
              --instancia 0             idInstancia de AI_HELLO
              --corrida exactitud-n     nombre de corrida de AI_HELLO

            Protocolo (D-10):
              --k 5                     fotos de alta por persona (3 a 10)
              --n 2,5,10,20,50,100,150  tamaños de galería
              --repeticiones 30         particiones al azar
              --semilla 1
              --desconocidos N          identidades fuera de la galería (por defecto, 1/4 del total)
              --umbral T                tau fijo; si falta, se calibra con pares
              --criterio exactitud      al calibrar: exactitud, eer o far1
              --pares 3000              pares de cada clase para calibrar
              --barrido -0.2:1:0.01     desde:hasta:paso de tau
              --hilos N                 hilos de cálculo (por defecto, los núcleos)
              --salida data/exactitud-n

            Métricas, por repetición, como fracción de las sondas (en los CSV, de 0 a 1):
              ic                identificación correcta: conocidos aceptados como su identidad
              confusion         conocidos aceptados como otra identidad de la galería
              falso_rechazo     conocidos que quedan como desconocidos
                                (ic + confusion + falso_rechazo = 1)
              falsa_aceptacion  desconocidos aceptados como alguien de la galería
              rango1            conocidos cuya identidad más parecida es la correcta (sin umbral)
              balanceada        (ic + 1 - falsa_aceptacion) / 2
            Se acepta si la mejor similitud coseno es mayor o igual que tau. Los *_media y *_desv de los
            CSV son la media y la desviación estándar muestral entre repeticiones.
            En calibracion.csv: tar = pares de la misma persona aceptados, far = pares de personas
            distintas aceptados, exactitud = (tar + 1 - far) / 2.

            Gráficas (SVG para el informe y la presentación):
              --graficas                además de los CSV, dibuja las figuras y tablas en <salida>/graficas
                                        (lo mismo que java -cp build exactitudn.Graficas <salida>; ver su --ayuda)

            Salidas: metricas_por_n.csv, barrido_tau.csv, repeticiones.csv, calibracion.csv, resumen.txt y
            corrida.properties (metadatos: dataset, modelo, parámetros y SHA-256 de cada archivo; sin él no se dibuja)
            """;

    /** Mal uso de la línea de órdenes: se muestra el mensaje y se sale con 2. */
    private static final class Uso extends Exception {
        private static final long serialVersionUID = 1L;

        Uso(String m) {
            super(m);
        }
    }

    private static final class Opciones {
        Path entrada;
        Path cache;
        Path salida = Path.of("data", "exactitud-n");
        final List<String> controladores = new ArrayList<>();
        byte[] modelo;
        boolean recalcular;
        boolean soloVectores;
        boolean graficas;
        boolean ayuda;
        /** "controller" o "cache": de dónde salieron los vectores de esta corrida. */
        String origenVectores;
        int lote = 16;
        int enVuelo = 2;
        int pares = 3000;
        Double umbral;
        String criterio = "exactitud";
        double[] barrido = rango("-0.2:1:0.01");
        final ClienteIA.Opciones red = new ClienteIA.Opciones();
        final Evaluacion.Parametros eval = new Evaluacion.Parametros();
    }

    public static void main(String[] args) {
        // UTF-8 salvo que la consola declare otra codificación (Windows).
        PrintStream salida = enCodificacionDeConsola(System.out, "stdout.encoding");
        PrintStream errores = enCodificacionDeConsola(System.err, "stderr.encoding");
        System.exit(ejecutar(args, salida, errores));
    }

    static PrintStream enCodificacionDeConsola(PrintStream p, String propiedad) {
        String nombre = System.getProperty(propiedad);
        // Con LANG=C la propiedad dice ASCII: en ese caso es mejor UTF-8 que signos de interrogación.
        java.nio.charset.Charset c = nombre == null || nombre.startsWith("ANSI") || nombre.equals("US-ASCII")
                ? StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(nombre);
        return new PrintStream(p, true, c);
    }

    /** @return código de salida: 0 bien, 1 error, 2 mal uso */
    public static int ejecutar(String[] args, PrintStream salida, PrintStream errores) {
        try {
            Opciones o = leer(args);
            if (o.ayuda) {
                salida.print(AYUDA);
                return 0;
            }
            correr(o, salida);
            return 0;
        } catch (Uso e) {
            errores.println("error: " + e.getMessage());
            errores.println("(--ayuda muestra las opciones)");
            return 2;
        } catch (IOException | IllegalArgumentException e) {
            errores.println("error: " + (e instanceof java.nio.file.NoSuchFileException
                    ? "no existe el archivo " + e.getMessage() : e.getMessage()));
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            errores.println("interrumpido");
            return 1;
        }
    }

    private static Opciones leer(String[] args) throws Uso, IOException {
        Opciones o = new Opciones();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--ayuda", "-h", "--help" -> o.ayuda = true;
                case "--recalcular" -> o.recalcular = true;
                case "--solo-vectores" -> o.soloVectores = true;
                case "--graficas" -> o.graficas = true;
                default -> {
                    if (i + 1 >= args.length) throw new Uso("opción desconocida o sin valor: " + a);
                    String v = args[++i];
                    try {
                        switch (a) {
                            case "--entrada" -> o.entrada = Path.of(v);
                            case "--cache" -> o.cache = Path.of(v);
                            case "--salida" -> o.salida = Path.of(v);
                            case "--controller" -> o.controladores.add(v);
                            case "--modelo" -> o.modelo = sha(v);
                            case "--modelo-archivo" -> o.modelo = Cable.sha256(Files.readAllBytes(Path.of(v)));
                            case "--lote" -> o.lote = Integer.parseInt(v);
                            case "--en-vuelo" -> o.enVuelo = Integer.parseInt(v);
                            case "--plazo-ms" -> o.red.plazoMs = Integer.parseInt(v);
                            case "--espera-modelo-ms" -> o.red.esperaModeloMs = Integer.parseInt(v);
                            case "--instancia" -> o.red.idInstancia = Integer.parseInt(v);
                            case "--corrida" -> o.red.corrida = v;
                            case "--k" -> o.eval.k = Integer.parseInt(v);
                            case "--n" -> o.eval.n = Arrays.stream(v.split(",")).map(String::trim)
                                    .mapToInt(Integer::parseInt).distinct().sorted().toArray();
                            case "--repeticiones" -> o.eval.repeticiones = Integer.parseInt(v);
                            case "--semilla" -> o.eval.semilla = Long.parseLong(v);
                            case "--desconocidos" -> o.eval.desconocidos = Integer.parseInt(v);
                            case "--umbral" -> o.umbral = Double.parseDouble(v);
                            case "--criterio" -> o.criterio = v;
                            case "--pares" -> o.pares = Integer.parseInt(v);
                            case "--barrido" -> o.barrido = rango(v);
                            case "--hilos" -> o.eval.hilos = Integer.parseInt(v);
                            default -> throw new Uso("opción desconocida: " + a);
                        }
                    } catch (IllegalArgumentException e) {
                        throw new Uso("valor inválido para " + a + ": " + v);
                    }
                }
            }
        }
        if (o.ayuda) return o;
        if (o.entrada == null && o.cache == null) throw new Uso("falta --entrada o --cache");
        if (!o.criterio.matches("exactitud|eer|far1")) throw new Uso("--criterio es exactitud, eer o far1");
        if (o.eval.k < 3 || o.eval.k > 10) throw new Uso("--k va de 3 a 10");
        if (o.lote < 1 || o.lote > Cable.LOTE_MAX) throw new Uso("--lote va de 1 a 64");
        if (o.enVuelo < 1) throw new Uso("--en-vuelo mínimo 1");
        if (o.red.plazoMs < 1) throw new Uso("--plazo-ms mínimo 1");
        if (o.red.idInstancia < 0 || o.red.idInstancia > 255) throw new Uso("--instancia va de 0 a 255");
        if (o.controladores.size() > 2) throw new Uso("como máximo dos --controller");
        if (o.eval.n.length == 0 || o.eval.repeticiones < 1) throw new Uso("--n o --repeticiones inválidos");
        return o;
    }

    private static byte[] sha(String hex) {
        byte[] b = Cable.deHex(hex);
        if (b.length != Cable.BYTES_SHA) throw new IllegalArgumentException("un SHA-256 tiene 64 dígitos");
        return b;
    }

    static double[] rango(String texto) {
        String[] p = texto.split(":");
        if (p.length != 3) throw new IllegalArgumentException("se espera desde:hasta:paso");
        double desde = Double.parseDouble(p[0]);
        double hasta = Double.parseDouble(p[1]);
        double paso = Double.parseDouble(p[2]);
        if (!(paso > 0) || !(hasta >= desde) || (hasta - desde) / paso > 10_000) {
            throw new IllegalArgumentException("barrido inválido: " + texto);
        }
        int n = (int) Math.floor((hasta - desde) / paso + 1e-9) + 1;
        double[] r = new double[n];
        // Redondeo a 9 decimales: 0.7 y no 0.7000000000000001.
        for (int i = 0; i < n; i++) r[i] = Math.rint((desde + i * paso) * 1e9) / 1e9;
        return r;
    }

    private static void correr(Opciones o, PrintStream salida) throws IOException, InterruptedException {
        StringBuilder origen = new StringBuilder();
        Vectores vec = vectores(o, origen, salida);
        if (o.soloVectores) {
            salida.print(origen);
            return;
        }
        Conjunto c = Conjunto.de(vec.etiquetas(), vec.v());

        Calibracion.Pares pares = null;
        Calibracion.Resultado cal = null;
        try {
            // Semilla distinta de las de las repeticiones.
            pares = Calibracion.generar(c, o.pares, Evaluacion.mezclar(o.eval.semilla, -1));
            cal = Calibracion.calibrar(pares);
        } catch (IllegalArgumentException e) {
            if (o.umbral == null) throw e;
            salida.println("aviso: sin calibración: " + e.getMessage());
        }

        double tau;
        String origenTau;
        if (o.umbral != null) {
            tau = o.umbral;
            origenTau = "indicado con --umbral";
        } else {
            Calibracion.Punto q = switch (o.criterio) {
                case "eer" -> cal.eer();
                case "far1" -> cal.far1();
                default -> cal.mejor();
            };
            if (q == null) throw new IllegalArgumentException("ningún umbral cumple el criterio " + o.criterio);
            tau = q.tau();
            origenTau = "calibrado con pares de estos mismos datos, criterio " + o.criterio;
        }
        o.eval.taus = new double[o.barrido.length + 1];
        o.eval.taus[0] = tau;
        System.arraycopy(o.barrido, 0, o.eval.taus, 1, o.barrido.length);

        long inicio = System.nanoTime();
        Evaluacion.Resultado r = Evaluacion.ejecutar(c, o.eval);
        double segundos = (System.nanoTime() - inicio) / 1e9;

        Informe.escribirCsv(o.salida, o.eval, r, pares);
        String resumen = Informe.resumen(origen.toString(), c, o.eval, r, pares, cal, origenTau);
        Files.writeString(o.salida.resolve("resumen.txt"), resumen, StandardCharsets.UTF_8);
        Corrida.escribir(o.salida, vec, o.origenVectores, o.controladores, c, o.eval, r, pares, cal, origenTau,
                o.umbral != null ? "umbral" : o.criterio);
        salida.print(resumen);
        salida.printf("%nCálculo: %.2f s con %d hilos. Archivos en %s%n", segundos, o.eval.hilos,
                o.salida.toAbsolutePath().normalize());
        if (o.graficas) {
            List<String> avisos = new ArrayList<>();
            List<Path> figuras = Graficas.generar(List.of(o.salida), List.of(), null, false, "auto", avisos);
            for (String a : avisos) salida.println("aviso: " + a);
            salida.println("Gráficas y tablas para el informe:");
            for (Path f : figuras) salida.println("  " + f);
        }
    }

    /** Lee el caché o pide los embeddings; describe en {@code origen} de dónde salieron. */
    private static Vectores vectores(Opciones o, StringBuilder origen, PrintStream salida)
            throws IOException, InterruptedException {
        Cubs cubs = o.entrada == null ? null : Cubs.leer(o.entrada);
        Path cache = o.cache;
        if (cache == null && cubs != null) {
            // Sin modelo no se sabe qué caché buscar.
            if (o.modelo == null) throw new IllegalArgumentException("falta --modelo (o --modelo-archivo)");
            cache = o.salida.resolve("vectores-" + Cable.hex(cubs.sha).substring(0, 12) + "-"
                    + Cable.hex(o.modelo).substring(0, 12) + ".vec");
        }
        if (!o.recalcular && Files.exists(cache)) {
            Vectores v = Vectores.leer(cache);
            if (cubs != null && !Arrays.equals(v.shaDataset(), cubs.sha)) {
                throw new IllegalArgumentException("el caché " + cache + " es de otro dataset (usar --recalcular)");
            }
            if (o.modelo != null && !Arrays.equals(v.shaModelo(), o.modelo)) {
                throw new IllegalArgumentException("el caché " + cache + " es de otro modelo (usar --recalcular)");
            }
            o.origenVectores = "cache";
            origen.append("Vectores: caché ").append(cache).append('\n');
            origen.append("Dataset ").append(Cable.hex(v.shaDataset())).append('\n');
            origen.append("Modelo  ").append(Cable.hex(v.shaModelo())).append('\n');
            return v;
        }
        if (cubs == null || o.modelo == null || o.controladores.isEmpty()) {
            throw new IllegalArgumentException(
                    "para calcular vectores hacen falta --entrada, --modelo y al menos un --controller");
        }
        long inicio = System.nanoTime();
        float[][] v;
        try (ClienteIA cliente = new ClienteIA(o.controladores, o.red)) {
            v = cliente.embedTodo(o.modelo, cubs.recortes, o.lote, o.enVuelo);
            salida.printf("%d embeddings en %.2f s (%s)%n", v.length, (System.nanoTime() - inicio) / 1e9,
                    cliente.contadores);
        }
        Vectores r = new Vectores(cubs.sha, o.modelo, cubs.etiquetas, v);
        r.guardar(cache);
        o.origenVectores = "controller";
        origen.append("Vectores: AIController ").append(o.controladores).append(", guardados en ").append(cache)
                .append('\n');
        origen.append("Dataset ").append(Cable.hex(cubs.sha)).append('\n');
        origen.append("Modelo  ").append(Cable.hex(o.modelo)).append('\n');
        return r;
    }
}
