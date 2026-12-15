package exactitudn;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Metadatos de una corrida de {@link Principal}: el archivo {@code corrida.properties} que se escribe junto a los
 * CSV. Dice con qué datos y con qué modelo se midió, con qué parámetros, y guarda el SHA-256 de cada archivo de
 * resultados.
 *
 * <p>Para qué sirve: {@link Graficas} solo dibuja salidas que traen estos metadatos y cuyos archivos no cambiaron
 * desde que la herramienta los escribió. Así una hoja de cálculo armada a mano, un CSV editado o una carpeta de
 * pruebas no se dibujan como si fueran una medición (para probar el dibujo existe {@code --demo}, que sella cada
 * figura con DEMO). No prueba que el modelo esté entrenado: eso lo dicen el SHA-256 del modelo y del dataset, que
 * las figuras imprimen al pie para cotejarlos con los de Jose y Aarón.
 *
 * <p>Formato: líneas {@code clave=valor} (Java {@link Properties}, UTF-8), valores sin barras invertidas.
 */
final class Corrida {
    static final String FORMATO = "exactitudn-corrida-1";
    static final String ARCHIVO = "corrida.properties";
    /** Archivos de resultados cuyo SHA-256 queda en los metadatos. */
    static final List<String> ARCHIVOS = List.of("metricas_por_n.csv", "barrido_tau.csv", "repeticiones.csv",
            "calibracion.csv", "resumen.txt");
    /**
     * Modelos que son ejemplos de los documentos y de las pruebas, no pesos entrenados: SHA-256 de "emb2"
     * ({@code interfaces.md} §3, {@code SimuladorAI}). Una salida medida con ellos solo se dibuja con {@code --demo}.
     */
    static final Set<String> MODELOS_DE_EJEMPLO =
            Set.of("ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca5");

    private final Properties p;

    private Corrida(Properties p) {
        this.p = p;
    }

    // ---------------------------------------------------------------------------------- escribir

    private static String limpio(String s) {
        return s == null ? "" : s.replaceAll("[\\\\\\p{Cntrl}]", "_");
    }

    private static String num(double v) {
        return Double.toString(v);
    }

    /**
     * Escribe {@code corrida.properties} en {@code carpeta}; los CSV y {@code resumen.txt} ya deben estar escritos.
     *
     * @param origenVectores "controller" si los embeddings se pidieron en esta corrida, "cache" si salieron del caché
     * @param pares {@code null} si no hubo calibración (entonces {@code calibracion.csv} no es de esta corrida)
     */
    static void escribir(Path carpeta, Vectores vec, String origenVectores, List<String> controllers, Conjunto c,
            Evaluacion.Parametros param, Evaluacion.Resultado r, Calibracion.Pares pares, Calibracion.Resultado cal,
            String origenTau, String criterio) throws IOException {
        Map<String, String> m = new TreeMap<>();
        m.put("formato", FORMATO);
        m.put("herramienta", "exactitudn.Principal");
        m.put("fecha_utc", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        m.put("java", limpio(System.getProperty("java.version")));
        m.put("so", limpio(System.getProperty("os.name")));
        m.put("dataset_sha256", Cable.hex(vec.shaDataset()));
        m.put("modelo_sha256", Cable.hex(vec.shaModelo()));
        m.put("vectores_origen", origenVectores);
        if (!controllers.isEmpty()) m.put("controllers", limpio(String.join(",", controllers)));
        m.put("dimension", Integer.toString(vec.v()[0].length));
        m.put("identidades", Integer.toString(c.identidades()));
        m.put("fotos", Integer.toString(c.totalFotos()));
        m.put("k", Integer.toString(param.k));
        m.put("repeticiones", Integer.toString(r.repeticiones()));
        m.put("semilla", Long.toString(param.semilla));
        m.put("desconocidos", Integer.toString(r.desconocidos));
        m.put("n", joinInts(r.n));
        m.put("n_omitidos", joinInts(r.nOmitidos));
        m.put("tau", num(r.taus[0]));
        m.put("tau_origen", origenTau.startsWith("indicado") ? "umbral" : "calibrado");
        m.put("criterio", criterio);
        if (pares != null) {
            m.put("calibracion.pares_mismos", Integer.toString(pares.mismos().length));
            m.put("calibracion.pares_distintos", Integer.toString(pares.distintos().length));
            m.put("calibracion.auc", num(cal.auc()));
            punto(m, "calibracion.mejor", cal.mejor());
            punto(m, "calibracion.eer", cal.eer());
            m.put("calibracion.eer.error", num(cal.eer().error()));
            if (cal.far1() != null) punto(m, "calibracion.far1", cal.far1());
            punto(m, "verificacion_en_tau_usado", Calibracion.en(pares, r.taus[0]));
        }
        for (String a : ARCHIVOS) {
            // Un calibracion.csv de una corrida anterior no es de esta si ahora no hubo calibración.
            if (a.equals("calibracion.csv") && pares == null) continue;
            Path f = carpeta.resolve(a);
            if (Files.isRegularFile(f)) m.put("sha256." + a, Cable.hex(Cable.sha256(Files.readAllBytes(f))));
        }

        StringBuilder s = new StringBuilder();
        s.append("# Metadatos de la corrida de exactitudn.Principal. No editar a mano: exactitudn.Graficas\n");
        s.append("# comprueba el SHA-256 de cada archivo de resultados y se niega a dibujar si no coincide.\n");
        for (Map.Entry<String, String> e : m.entrySet()) s.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        Files.writeString(carpeta.resolve(ARCHIVO), s.toString(), StandardCharsets.UTF_8);
    }

    private static void punto(Map<String, String> m, String prefijo, Calibracion.Punto q) {
        m.put(prefijo + ".tau", num(q.tau()));
        m.put(prefijo + ".tar", num(q.tar()));
        m.put(prefijo + ".far", num(q.far()));
        m.put(prefijo + ".exactitud", num(q.exactitud()));
    }

    private static String joinInts(int[] x) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < x.length; i++) b.append(i > 0 ? "," : "").append(x[i]);
        return b.toString();
    }

    // ---------------------------------------------------------------------------------- leer y verificar

    /** @throws IllegalArgumentException si la carpeta no tiene metadatos válidos */
    static Corrida leer(Path carpeta) throws IOException {
        Path f = carpeta.resolve(ARCHIVO);
        if (!Files.isRegularFile(f)) {
            throw new IllegalArgumentException("falta " + ARCHIVO + " en " + carpeta + ": no es una salida de "
                    + "exactitudn.Principal y no se dibuja como si lo fuera (para probar el dibujo con datos de "
                    + "prueba: --demo)");
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        if (!FORMATO.equals(p.getProperty("formato"))) {
            throw new IllegalArgumentException(f + ": formato " + p.getProperty("formato") + ", se esperaba " + FORMATO);
        }
        Corrida c = new Corrida(p);
        for (String k : List.of("dataset_sha256", "modelo_sha256")) {
            String v = c.texto(k);
            if (v == null || !v.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(f + ": " + k + " no es un SHA-256 en hexadecimal");
            }
        }
        for (String k : List.of("tau", "k", "repeticiones", "n", "fecha_utc")) {
            if (c.texto(k) == null) throw new IllegalArgumentException(f + ": falta " + k);
        }
        return c;
    }

    /**
     * Comprueba que los archivos de {@code carpeta} son los que escribió la herramienta y que el modelo no es un
     * ejemplo. Los archivos que no figuran en los metadatos no se usan.
     *
     * @return los archivos de resultados verificados
     */
    Set<String> verificar(Path carpeta) throws IOException {
        String modelo = texto("modelo_sha256");
        if (MODELOS_DE_EJEMPLO.contains(modelo)) {
            throw new IllegalArgumentException("el modelo " + modelo.substring(0, 12) + "… es el de los ejemplos de "
                    + "interfaces.md y del simulador, no pesos entrenados: la salida es de prueba y solo se dibuja "
                    + "con --demo");
        }
        Set<String> buenos = new TreeSet<>();
        for (String a : ARCHIVOS) {
            String esperado = texto("sha256." + a);
            Path f = carpeta.resolve(a);
            if (esperado == null) continue;
            if (!Files.isRegularFile(f)) {
                throw new IllegalArgumentException("falta " + a + ", que " + ARCHIVO + " declara");
            }
            String real = Cable.hex(Cable.sha256(Files.readAllBytes(f)));
            if (!real.equals(esperado)) {
                throw new IllegalArgumentException(a + " no coincide con su SHA-256 en " + ARCHIVO + ": se cambió "
                        + "después de la medición (o es de otra corrida). Vuelva a medir, o use --demo para dibujarlo "
                        + "como prueba");
            }
            buenos.add(a);
        }
        for (String obligatorio : List.of("metricas_por_n.csv", "barrido_tau.csv")) {
            if (!buenos.contains(obligatorio)) {
                throw new IllegalArgumentException(ARCHIVO + " no declara el SHA-256 de " + obligatorio);
            }
        }
        return buenos;
    }

    String texto(String clave) {
        String v = p.getProperty(clave);
        return v == null ? null : v.trim();
    }

    double numero(String clave) {
        String v = texto(clave);
        if (v == null || v.isEmpty()) return Double.NaN;
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(ARCHIVO + ": " + clave + " no es un número: " + v);
        }
    }

    int entero(String clave) {
        return (int) numero(clave);
    }

    int[] lista(String clave) {
        String v = texto(clave);
        if (v == null || v.isEmpty()) return new int[0];
        try {
            return Arrays.stream(v.split(",")).map(String::trim).mapToInt(Integer::parseInt).toArray();
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(ARCHIVO + ": " + clave + " no es una lista de enteros: " + v);
        }
    }

    boolean tiene(String clave) {
        return texto(clave) != null;
    }
}
