package exactitudn;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.DoubleUnaryOperator;

/**
 * Gráficas SVG y tablas para el informe y la presentación, a partir de la salida de {@link Principal}
 * ({@code metricas_por_n.csv}, {@code barrido_tau.csv}, {@code calibracion.csv} y {@code corrida.properties}).
 *
 * <p>Una carpeta (una corrida) da: {@code exactitud_vs_n.svg} (identificación correcta, exactitud balanceada,
 * rango 1 y la balanceada con el mejor tau de cada n), {@code errores_vs_n.svg} (falsa aceptación, falso rechazo y
 * confusión), {@code roc.svg} (TAR contra FAR de los pares), {@code tabla_informe.csv} (una fila por n, en por
 * ciento) y {@code verificacion.csv} (la columna "exactitud de verificación" de D-32). Varias carpetas (por ejemplo
 * un modelo por fila de D-32) dan además {@code comparacion_*.svg} con una línea por corrida y
 * {@code verificacion_d32.csv} con una fila por corrida.
 *
 * <p>Salvaguarda: sin {@code corrida.properties} verificado (formato, SHA-256 de cada archivo, modelo que no sea el
 * de los ejemplos) se niega a dibujar y no escribe nada. Con {@code --demo} dibuja cualquier carpeta de CSV, pero
 * sella cada figura con DEMO y antepone {@code DEMO-} al nombre de cada archivo.
 *
 * <p>Un solo hilo: es dibujo de unos cientos de puntos.
 */
public final class Graficas {
    private Graficas() {}

    static final String AYUDA = """
            Gráficas SVG y tablas para el informe, a partir de la salida de exactitudn.Principal.

            Uso: java -cp build exactitudn.Graficas [opciones] <carpeta> [<carpeta> ...]

              <carpeta>               la --salida de exactitudn.Principal (con corrida.properties).
                                      Varias carpetas = varias corridas que se comparan (hasta 6).
              --salida <carpeta>      dónde escribir. Una corrida: por defecto <carpeta>/graficas.
                                      Varias: obligatoria (ahí van las comparaciones; cada corrida
                                      deja además sus propias figuras en <carpeta>/graficas).
              --etiqueta <texto>      nombre de cada corrida en la leyenda y en las tablas; repetir la
                                      opción en el orden de las carpetas. Por defecto, el nombre de la carpeta.
              --escala-n auto|log|lineal
                                      escala del eje n (auto: logarítmica si n máximo >= 10 veces el mínimo)
              --demo                  dibuja cualquier carpeta de CSV aunque no tenga metadatos verificados
                                      (datos de prueba). Cada figura sale con DEMO, y los archivos también.

            Sin --demo, se niega a dibujar si falta corrida.properties, si algún CSV cambió después de la
            medición o si el modelo es el de los ejemplos (SHA-256 de "emb2").

            Salidas (con --demo, todas con el prefijo DEMO-):
              exactitud_vs_n.svg  errores_vs_n.svg  roc.svg  tabla_informe.csv  verificacion.csv
              comparacion_balanceada_vs_n.svg  comparacion_ic_vs_n.svg  comparacion_roc.svg  verificacion_d32.csv
            """;

    private static final int MAX_CORRIDAS = Grafica.MAX_SERIES;

    // ---------------------------------------------------------------------------------- lectura de CSV

    /** CSV numérico con cabecera; las líneas que empiezan con # son comentarios. */
    static final class Tabla {
        final String nombre;
        final List<String> comentarios = new ArrayList<>();
        final List<String> columnas = new ArrayList<>();
        final List<double[]> filas = new ArrayList<>();

        private Tabla(String nombre) {
            this.nombre = nombre;
        }

        static Tabla leer(Path f) throws IOException {
            Tabla t = new Tabla(f.getFileName().toString());
            List<String> lineas = Files.readAllLines(f, StandardCharsets.UTF_8);
            for (int i = 0; i < lineas.size(); i++) {
                String l = lineas.get(i).strip();
                if (l.isEmpty()) continue;
                if (l.startsWith("#")) {
                    t.comentarios.add(l);
                    continue;
                }
                String[] c = l.split(",", -1);
                if (t.columnas.isEmpty()) {
                    for (String x : c) t.columnas.add(x.strip());
                    continue;
                }
                if (c.length != t.columnas.size()) {
                    throw new IllegalArgumentException(t.nombre + ", línea " + (i + 1) + ": " + c.length
                            + " columnas y la cabecera tiene " + t.columnas.size());
                }
                double[] v = new double[c.length];
                for (int j = 0; j < c.length; j++) {
                    try {
                        v[j] = Double.parseDouble(c[j].strip());
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException(t.nombre + ", línea " + (i + 1) + ", columna "
                                + t.columnas.get(j) + ": no es un número: " + c[j]);
                    }
                    if (!Double.isFinite(v[j])) {
                        throw new IllegalArgumentException(t.nombre + ", línea " + (i + 1) + ", columna "
                                + t.columnas.get(j) + ": valor no finito");
                    }
                }
                t.filas.add(v);
            }
            if (t.columnas.isEmpty() || t.filas.isEmpty()) throw new IllegalArgumentException(t.nombre + ": sin filas");
            return t;
        }

        int col(String nombreColumna) {
            int i = columnas.indexOf(nombreColumna);
            if (i < 0) throw new IllegalArgumentException(nombre + ": falta la columna " + nombreColumna);
            return i;
        }

        boolean marcaSintetica() {
            for (String c : comentarios) {
                String x = c.toUpperCase(Locale.ROOT).replace('É', 'E');
                if (x.contains("SINTETIC")) return true;
            }
            return false;
        }
    }

    /** Una fila de {@code metricas_por_n.csv} o {@code barrido_tau.csv}. */
    record Fila(int n, int k, double tau, int repeticiones, double conocidas, double desconocidas, double[] media,
            double[] desv) {}

    private static List<Fila> filas(Tabla t, boolean conSondas) {
        int cn = t.col("n");
        int ck = t.col("k");
        int ct = t.col("tau");
        int cr = t.col("repeticiones");
        int cc = conSondas ? t.col("sondas_conocidas") : -1;
        int cd = conSondas ? t.col("sondas_desconocidas") : -1;
        int[] cm = new int[Evaluacion.METRICAS];
        int[] cs = new int[Evaluacion.METRICAS];
        for (int m = 0; m < Evaluacion.METRICAS; m++) {
            cm[m] = t.col(Evaluacion.NOMBRES[m] + "_media");
            cs[m] = t.col(Evaluacion.NOMBRES[m] + "_desv");
        }
        List<Fila> r = new ArrayList<>();
        int linea = 1;
        for (double[] v : t.filas) {
            linea++;
            if (v[cn] < 1 || v[cn] != Math.rint(v[cn])) {
                throw new IllegalArgumentException(t.nombre + ", fila " + linea + ": n debe ser un entero positivo");
            }
            double[] media = new double[Evaluacion.METRICAS];
            double[] desv = new double[Evaluacion.METRICAS];
            for (int m = 0; m < Evaluacion.METRICAS; m++) {
                media[m] = v[cm[m]];
                desv[m] = v[cs[m]];
                if (media[m] < -1e-9 || media[m] > 1 + 1e-9 || desv[m] < 0) {
                    throw new IllegalArgumentException(t.nombre + ", fila " + linea + ", " + Evaluacion.NOMBRES[m]
                            + ": las fracciones van de 0 a 1 y la desviación no es negativa");
                }
            }
            r.add(new Fila((int) v[cn], (int) v[ck], v[ct], (int) v[cr], conSondas ? v[cc] : Double.NaN,
                    conSondas ? v[cd] : Double.NaN, media, desv));
        }
        return r;
    }

    /** Una corrida: sus CSV, ya leídos, y sus metadatos si fueron verificados. */
    static final class Medicion {
        final Path carpeta;
        final String etiqueta;
        /** {@code null} con --demo. */
        final Corrida meta;
        final List<Fila> porN;
        final List<Fila> barrido;
        /** Filas {tau, tar, far, exactitud}; {@code null} si no hay calibracion.csv de esta corrida. */
        final List<double[]> calibracion;

        Medicion(Path carpeta, String etiqueta, Corrida meta, List<Fila> porN, List<Fila> barrido,
                List<double[]> calibracion) {
            this.carpeta = carpeta;
            this.etiqueta = etiqueta;
            this.meta = meta;
            this.porN = porN;
            this.barrido = barrido;
            this.calibracion = calibracion;
        }

        double tau() {
            return porN.get(0).tau();
        }

        int[] ns() {
            return porN.stream().mapToInt(Fila::n).toArray();
        }

        /** La fila del barrido con la mayor exactitud balanceada para {@code n} (la primera si empatan). */
        Fila mejorTau(int n) {
            Fila mejor = null;
            for (Fila f : barrido) {
                if (f.n() == n && (mejor == null || f.media()[Evaluacion.BAL] > mejor.media()[Evaluacion.BAL])) mejor = f;
            }
            return mejor;
        }

        static Medicion leer(Path carpeta, String etiqueta, boolean demo, List<String> avisos) throws IOException {
            Path pn = carpeta.resolve("metricas_por_n.csv");
            Path pb = carpeta.resolve("barrido_tau.csv");
            Path pc = carpeta.resolve("calibracion.csv");
            if (!Files.isDirectory(carpeta)) throw new IllegalArgumentException("no es una carpeta: " + carpeta);
            Corrida meta = null;
            Set<String> verificados = Set.of();
            if (!demo) {
                meta = Corrida.leer(carpeta);
                verificados = meta.verificar(carpeta);
            }
            if (!Files.isRegularFile(pn) || !Files.isRegularFile(pb)) {
                throw new IllegalArgumentException("faltan metricas_por_n.csv o barrido_tau.csv en " + carpeta
                        + " (la carpeta es la --salida de exactitudn.Principal)");
            }
            Tabla tn = Tabla.leer(pn);
            Tabla tb = Tabla.leer(pb);
            List<double[]> cal = null;
            if (Files.isRegularFile(pc)) {
                if (demo || verificados.contains("calibracion.csv")) {
                    Tabla t = Tabla.leer(pc);
                    int ct = t.col("tau");
                    int cr = t.col("tar");
                    int cf = t.col("far");
                    int ce = t.col("exactitud");
                    cal = new ArrayList<>();
                    for (double[] v : t.filas) cal.add(new double[] {v[ct], v[cr], v[cf], v[ce]});
                    if (!demo && t.marcaSintetica()) throw sintetica(t.nombre);
                } else {
                    avisos.add(carpeta + ": calibracion.csv no figura en " + Corrida.ARCHIVO + " (es de otra corrida): "
                            + "se ignora");
                }
            }
            if (!demo && (tn.marcaSintetica() || tb.marcaSintetica())) throw sintetica(tn.nombre + " o " + tb.nombre);
            List<Fila> porN = filas(tn, true);
            List<Fila> barrido = filas(tb, false);
            for (int i = 1; i < porN.size(); i++) {
                if (porN.get(i).n() <= porN.get(i - 1).n()) {
                    throw new IllegalArgumentException("metricas_por_n.csv: los n deben ir de menor a mayor sin repetirse");
                }
            }
            Medicion m = new Medicion(carpeta, etiqueta, meta, porN, barrido, cal);
            if (meta != null) coherente(meta, m);
            return m;
        }

        private static IllegalArgumentException sintetica(String archivo) {
            return new IllegalArgumentException(archivo + " se declara SINTÉTICO en su cabecera: solo se dibuja con --demo");
        }

        private static void coherente(Corrida meta, Medicion m) {
            Fila f = m.porN.get(0);
            if (!Arrays.equals(meta.lista("n"), m.ns()) || meta.entero("k") != f.k()
                    || meta.entero("repeticiones") != f.repeticiones() || Math.abs(meta.numero("tau") - f.tau()) > 1e-6) {
                throw new IllegalArgumentException("metricas_por_n.csv no corresponde a " + Corrida.ARCHIVO
                        + " (n, k, repeticiones o tau distintos)");
            }
        }
    }

    // ---------------------------------------------------------------------------------- utilidades de texto

    private static String f(String formato, Object... a) {
        return String.format(Locale.ROOT, formato, a);
    }

    private static String corto(String hex) {
        return hex.substring(0, 12) + "…";
    }

    static List<String> partir(String texto, int max) {
        List<String> r = new ArrayList<>();
        StringBuilder l = new StringBuilder();
        for (String p : texto.split(" ")) {
            if (l.length() > 0 && l.length() + 1 + p.length() > max) {
                r.add(l.toString());
                l.setLength(0);
            }
            if (l.length() > 0) l.append(' ');
            l.append(p);
        }
        if (l.length() > 0) r.add(l.toString());
        return r;
    }

    private static String csv(String s) {
        return s.matches("[^,\"\\r\\n]*") ? s : "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String pct(double fraccion) {
        return f("%.2f", 100 * fraccion);
    }

    // ---------------------------------------------------------------------------------- ejes

    /** Eje n: los n medidos son las marcas (las que no quepan se omiten), logarítmico si abarcan una década. */
    static Grafica.Eje ejeN(int[] ns, String escala) {
        int[] s = Arrays.stream(ns).distinct().sorted().toArray();
        boolean log = switch (escala) {
            case "log" -> true;
            case "lineal" -> false;
            case "auto" -> s.length > 1 && s[s.length - 1] >= 10.0 * s[0];
            default -> throw new IllegalArgumentException("--escala-n es auto, log o lineal");
        };
        double lo = log ? Math.log10(s[0]) : s[0];
        double hi = log ? Math.log10(s[s.length - 1]) : s[s.length - 1];
        double pad = hi > lo ? 0.04 * (hi - lo) : (log ? 0.3 : Math.max(1, s[0] * 0.5));
        double min = log ? Math.pow(10, lo - pad) : lo - pad;
        double max = log ? Math.pow(10, hi + pad) : hi + pad;
        double ancho = Grafica.DER - Grafica.IZQ;
        double origen = lo - pad;
        double largo = hi - lo + 2 * pad;
        DoubleUnaryOperator posicion = v -> ((log ? Math.log10(v) : v) - origen) / largo * ancho;
        List<Integer> marcas = new ArrayList<>();
        double ultimo = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < s.length; i++) {
            double pos = posicion.applyAsDouble(s[i]);
            if (pos - ultimo >= 46) {
                marcas.add(s[i]);
                ultimo = pos;
            } else if (i == s.length - 1) {
                // El último n siempre se rotula: cede su lugar a los anteriores que estorben.
                while (!marcas.isEmpty() && pos - posicion.applyAsDouble(marcas.get(marcas.size() - 1)) < 46) {
                    marcas.remove(marcas.size() - 1);
                }
                marcas.add(s[i]);
            }
        }
        double[] valores = marcas.stream().mapToDouble(Integer::doubleValue).toArray();
        String[] textos = marcas.stream().map(String::valueOf).toArray(String[]::new);
        return Grafica.Eje.conMarcas(min, max, log, valores, textos,
                "n = personas en la galería" + (log ? " (escala logarítmica)" : ""));
    }

    private static Grafica.Eje ejeYExactitud(List<Grafica.Serie> series) {
        double minimo = 100;
        for (Grafica.Serie s : series) {
            for (Grafica.Punto p : s.puntos()) minimo = Math.min(minimo, p.y() - (Double.isNaN(p.err()) ? 0 : p.err()));
        }
        double piso = Math.max(0, Math.floor((minimo - 3) / 10) * 10);
        return Grafica.Eje.lineal(piso, 100, false, "% de sondas, media ± desviación");
    }

    // ---------------------------------------------------------------------------------- gráficas

    private static String tip(String nombre, Fila f, int metrica) {
        return f("%s · n = %d: %.1f %% ± %.1f (%d repeticiones)", nombre, f.n(), 100 * f.media()[metrica],
                100 * f.desv()[metrica], f.repeticiones());
    }

    private static Grafica.Serie serie(String nombre, Medicion m, int metrica, boolean linea) {
        List<Grafica.Punto> p = new ArrayList<>();
        for (Fila fila : m.porN) {
            p.add(new Grafica.Punto(fila.n(), 100 * fila.media()[metrica], 100 * fila.desv()[metrica],
                    tip(nombre, fila, metrica)));
        }
        return new Grafica.Serie(nombre, p, linea, true, true);
    }

    /** Líneas de procedencia al pie de una figura: de qué corrida salen los números. */
    private static List<String> procedencia(List<Medicion> ms, boolean demo) {
        List<String> pie = new ArrayList<>();
        if (demo) {
            pie.add("DEMO: CSV leídos sin verificar (no hay corrida.properties comprobado). No son una medición.");
            return pie;
        }
        for (Medicion m : ms) {
            Corrida c = m.meta;
            String quien = ms.size() > 1 ? m.etiqueta + ": " : "";
            pie.add(quien + "corrida " + c.texto("fecha_utc") + " · dataset " + corto(c.texto("dataset_sha256"))
                    + " · modelo " + corto(c.texto("modelo_sha256")));
            if (ms.size() == 1) {
                pie.add(f("%s identidades, %s fotos · semilla %s · vectores: %s · %s", c.texto("identidades"),
                        c.texto("fotos"), c.texto("semilla"), c.texto("vectores_origen"), c.texto("herramienta")));
            }
        }
        return pie;
    }

    private static String descripcionTau(Medicion m, boolean demo) {
        if (demo || m.meta == null) return f("tau = %.4f", m.tau());
        String origen = "umbral".equals(m.meta.texto("tau_origen"))
                ? "indicado con --umbral"
                : "calibrado con pares de estos mismos datos, criterio " + m.meta.texto("criterio");
        return f("tau = %.4f (%s)", m.tau(), origen);
    }

    static Grafica.Dibujo exactitudVsN(Medicion m, String escala, boolean demo) {
        List<Grafica.Serie> series = new ArrayList<>();
        series.add(serie("Identificación correcta", m, Evaluacion.IC, true));
        series.add(serie("Exactitud balanceada", m, Evaluacion.BAL, true));
        series.add(serie("Rango 1 (sin umbral)", m, Evaluacion.RANGO1, true));
        List<Grafica.Punto> mejores = new ArrayList<>();
        for (Fila fila : m.porN) {
            Fila b = m.mejorTau(fila.n());
            if (b == null) continue;
            mejores.add(new Grafica.Punto(b.n(), 100 * b.media()[Evaluacion.BAL], 100 * b.desv()[Evaluacion.BAL],
                    f("Balanceada con el mejor tau para n = %d (tau = %.2f): %.1f %% ± %.1f · ident. correcta %.1f %% · "
                            + "falsa aceptación %.1f %%", b.n(), b.tau(), 100 * b.media()[Evaluacion.BAL],
                            100 * b.desv()[Evaluacion.BAL], 100 * b.media()[Evaluacion.IC],
                            100 * b.media()[Evaluacion.FA])));
        }
        if (!mejores.isEmpty()) {
            series.add(new Grafica.Serie("Balanceada con el mejor tau de cada n (optimista)", mejores, true, true, true));
        }
        Fila f0 = m.porN.get(0);
        List<String> sub = new ArrayList<>(partir(descripcionTau(m, demo) + " · k = " + f0.k() + " fotos de alta · "
                + f0.repeticiones() + " repeticiones. Línea: media; banda: ± 1 desviación estándar.", 105));
        return new Grafica.Dibujo("Exactitud contra el tamaño de la galería", sub, ejeN(m.ns(), escala),
                ejeYExactitud(series), series, procedencia(List.of(m), demo), demo,
                "Líneas de identificación correcta, exactitud balanceada, rango 1 y balanceada con el mejor tau, "
                        + "en función de n, de " + m.porN.size() + " tamaños de galería.");
    }

    static Grafica.Dibujo erroresVsN(Medicion m, String escala, boolean demo) {
        List<Grafica.Serie> series = new ArrayList<>();
        series.add(serie("Falsa aceptación (desconocido aceptado)", m, Evaluacion.FA, true));
        series.add(serie("Falso rechazo (conocido rechazado)", m, Evaluacion.FR, true));
        series.add(serie("Confusión (conocido, otra identidad)", m, Evaluacion.CONF, true));
        double techo = 5;
        for (Grafica.Serie s : series) for (Grafica.Punto p : s.puntos()) techo = Math.max(techo, (p.y() + p.err()) * 1.08);
        Fila f0 = m.porN.get(0);
        List<String> sub = new ArrayList<>(partir(descripcionTau(m, demo) + " · k = " + f0.k() + " · "
                + f0.repeticiones() + " repeticiones. Más abajo es mejor.", 105));
        return new Grafica.Dibujo("Errores contra el tamaño de la galería", sub, ejeN(m.ns(), escala),
                Grafica.Eje.lineal(0, techo, true, "% de sondas, media ± desviación"), series,
                procedencia(List.of(m), demo), demo,
                "Falsa aceptación, falso rechazo y confusión entre personas en función de n.");
    }

    /** TAR contra FAR de los pares de verificación, una línea por corrida. */
    static Grafica.Dibujo roc(List<Medicion> ms, boolean demo) {
        double minimo = Double.POSITIVE_INFINITY;
        for (Medicion m : ms) {
            for (double[] c : m.calibracion) if (c[2] > 0) minimo = Math.min(minimo, 100 * c[2]);
        }
        double piso = Double.isInfinite(minimo) ? 0.01 : Math.max(1e-4, Math.pow(10, Math.floor(Math.log10(minimo))));
        List<Double> decadas = new ArrayList<>();
        for (double v = piso; v <= 100 * 1.0001; v *= 10) decadas.add(v);
        double[] valores = decadas.stream().mapToDouble(Double::doubleValue).toArray();
        String[] textos = new String[valores.length];
        for (int i = 0; i < valores.length; i++) {
            textos[i] = valores[i] >= 1 ? Grafica.numero(valores[i], 0) : Grafica.numero(valores[i], (int) Math.ceil(-Math.log10(valores[i]) - 1e-9));
        }
        Grafica.Eje x = Grafica.Eje.conMarcas(piso, 100, true, valores, textos,
                "FAR: pares de personas distintas aceptados (%), escala logarítmica; FAR = 0 sobre el borde izquierdo");
        List<Grafica.Serie> series = new ArrayList<>();
        for (Medicion m : ms) {
            List<Grafica.Punto> puntos = new ArrayList<>();
            double[] previo = null;
            for (double[] c : m.calibracion) {
                double far = Math.max(piso, 100 * c[2]);
                double tar = 100 * c[1];
                if (previo != null && previo[0] == far && previo[1] == tar) continue;
                previo = new double[] {far, tar};
                puntos.add(new Grafica.Punto(far, tar, Double.NaN, null));
            }
            series.add(new Grafica.Serie(ms.size() == 1 ? "TAR contra FAR al variar tau" : m.etiqueta, puntos, true,
                    false, false));
        }
        if (ms.size() == 1 && ms.get(0).meta != null) {
            Corrida c = ms.get(0).meta;
            if (c.tiene("verificacion_en_tau_usado.far")) {
                series.add(marcaSuelta(f("tau usado (%.4f)", ms.get(0).tau()), piso,
                        c.numero("verificacion_en_tau_usado.far"), c.numero("verificacion_en_tau_usado.tar"),
                        f("tau usado = %.4f: TAR %.1f %%, FAR %.2f %%", ms.get(0).tau(),
                                100 * c.numero("verificacion_en_tau_usado.tar"),
                                100 * c.numero("verificacion_en_tau_usado.far"))));
            }
            if (c.tiene("calibracion.eer.far")) {
                series.add(marcaSuelta(f("EER (tau = %.4f)", c.numero("calibracion.eer.tau")), piso,
                        c.numero("calibracion.eer.far"), c.numero("calibracion.eer.tar"),
                        f("EER: tau = %.4f, TAR %.1f %%, FAR %.2f %%", c.numero("calibracion.eer.tau"),
                                100 * c.numero("calibracion.eer.tar"), 100 * c.numero("calibracion.eer.far"))));
            }
        }
        String detalle = "";
        if (ms.size() == 1 && ms.get(0).meta != null && ms.get(0).meta.tiene("calibracion.auc")) {
            Corrida c = ms.get(0).meta;
            detalle = f(" %d + %d pares; AUC = %.4f.", c.entero("calibracion.pares_mismos"),
                    c.entero("calibracion.pares_distintos"), c.numero("calibracion.auc"));
        }
        List<String> sub = partir("TAR: pares de la misma persona aceptados. Cada punto es un tau del barrido; arriba a "
                + "la izquierda es mejor." + detalle, 105);
        return new Grafica.Dibujo("Verificación de pares: TAR contra FAR", sub, x,
                Grafica.Eje.lineal(0, 100, false, "TAR: pares de la misma persona aceptados (%)"), series,
                procedencia(ms, demo), demo, "Curva de operación del verificador de pares al variar el umbral tau.");
    }

    private static Grafica.Serie marcaSuelta(String nombre, double piso, double far, double tar, String ayuda) {
        Grafica.Punto p = new Grafica.Punto(Math.max(piso, 100 * far), 100 * tar, Double.NaN, ayuda);
        return new Grafica.Serie(nombre, List.of(p), false, true, false);
    }

    /** Una línea por corrida para una métrica, a su propio tau. */
    static Grafica.Dibujo comparacion(List<Medicion> ms, int metrica, String titulo, String escala, boolean demo) {
        List<Grafica.Serie> series = new ArrayList<>();
        TreeSet<Integer> todos = new TreeSet<>();
        for (Medicion m : ms) {
            String nombre = m.etiqueta + f(" (tau = %.2f)", m.tau());
            series.add(serie(nombre, m, metrica, true));
            for (int n : m.ns()) todos.add(n);
        }
        int[] ns = todos.stream().mapToInt(Integer::intValue).toArray();
        List<String> sub = partir("Una línea por corrida, cada una con su tau (entre paréntesis). Línea: media; banda: "
                + "± 1 desviación estándar entre repeticiones.", 105);
        return new Grafica.Dibujo(titulo, sub, ejeN(ns, escala), ejeYExactitud(series), series, procedencia(ms, demo),
                demo, titulo + " en función de n, una línea por corrida: " + ms.size() + " corridas.");
    }

    // ---------------------------------------------------------------------------------- tablas

    static String tablaInforme(Medicion m, boolean demo) {
        StringBuilder s = new StringBuilder();
        if (demo) s.append("# DEMO: datos sin verificar. No es una medición.\n");
        s.append("n,sondas_conocidas,sondas_desconocidas,tau");
        for (String nombre : Evaluacion.NOMBRES) s.append(',').append(nombre).append("_pct,").append(nombre).append("_desv_pct");
        s.append(",mejor_tau,balanceada_mejor_tau_pct,balanceada_mejor_tau_desv_pct,ic_mejor_tau_pct,"
                + "falsa_aceptacion_mejor_tau_pct\n");
        for (Fila fila : m.porN) {
            s.append(f("%d,%.1f,%.1f,%.4f", fila.n(), fila.conocidas(), fila.desconocidas(), fila.tau()));
            for (int k = 0; k < Evaluacion.METRICAS; k++) {
                s.append(',').append(pct(fila.media()[k])).append(',').append(pct(fila.desv()[k]));
            }
            Fila b = m.mejorTau(fila.n());
            if (b == null) {
                s.append(",,,,,");
            } else {
                s.append(f(",%.4f,%s,%s,%s,%s", b.tau(), pct(b.media()[Evaluacion.BAL]), pct(b.desv()[Evaluacion.BAL]),
                        pct(b.media()[Evaluacion.IC]), pct(b.media()[Evaluacion.FA])));
            }
            s.append('\n');
        }
        return s.toString();
    }

    private static final String CABECERA_VERIFICACION = "etiqueta,modelo_sha256,dataset_sha256,pares_mismos,"
            + "pares_distintos,exactitud_verificacion_pct,tau_mejor,tar_en_mejor_pct,far_en_mejor_pct,eer_pct,auc,"
            + "tau_usado,exactitud_en_tau_usado_pct,tar_en_tau_usado_pct,far_en_tau_usado_pct\n";

    /**
     * Columna "exactitud de verificación" de D-32: exactitud de los pares de verificación, (TAR + 1 - FAR) / 2, con el
     * tau que la maximiza. Ese tau se elige con los mismos pares: es algo optimista. Las columnas "en_tau_usado" miden
     * con el tau de la corrida (el mismo para todas si se pasó {@code --umbral}), así que se pueden comparar entre
     * filas.
     */
    static String verificacion(List<Medicion> ms, boolean demo) {
        StringBuilder s = new StringBuilder();
        if (demo) s.append("# DEMO: datos sin verificar. Mejor exactitud tomada del barrido de tau, no de la calibración.\n");
        s.append(CABECERA_VERIFICACION);
        for (Medicion m : ms) {
            s.append(csv(m.etiqueta)).append(',');
            Corrida c = m.meta;
            if (c != null) {
                s.append(c.texto("modelo_sha256")).append(',').append(c.texto("dataset_sha256")).append(',');
                if (c.tiene("calibracion.mejor.exactitud")) {
                    s.append(f("%d,%d,%s,%.4f,%s,%s,%s,%.4f,%.4f,%s,%s,%s\n", c.entero("calibracion.pares_mismos"),
                            c.entero("calibracion.pares_distintos"), pct(c.numero("calibracion.mejor.exactitud")),
                            c.numero("calibracion.mejor.tau"), pct(c.numero("calibracion.mejor.tar")),
                            pct(c.numero("calibracion.mejor.far")), pct(c.numero("calibracion.eer.error")),
                            c.numero("calibracion.auc"), m.tau(),
                            pct(c.numero("verificacion_en_tau_usado.exactitud")),
                            pct(c.numero("verificacion_en_tau_usado.tar")),
                            pct(c.numero("verificacion_en_tau_usado.far"))));
                } else {
                    s.append(",,,,,,,,,,,\n");
                }
            } else {
                s.append(",,,");
                double[] mejor = null;
                if (m.calibracion != null) {
                    for (double[] r : m.calibracion) if (mejor == null || r[3] > mejor[3]) mejor = r;
                }
                if (mejor == null) s.append(",,,,,,,,,,\n");
                else s.append(f(",%s,%.4f,%s,%s,,,,,,\n", pct(mejor[3]), mejor[0], pct(mejor[1]), pct(mejor[2])));
            }
        }
        return s.toString();
    }

    // ---------------------------------------------------------------------------------- orquestación

    private static Path nombre(Path carpeta, boolean demo, String archivo) {
        return carpeta.resolve((demo ? "DEMO-" : "") + archivo);
    }

    private static String etiquetaPorDefecto(Path carpeta) {
        Path n = carpeta.toAbsolutePath().normalize().getFileName();
        return n == null ? carpeta.toString() : n.toString();
    }

    /**
     * Lee y verifica todo, arma todos los archivos y solo entonces escribe: si algo se rechaza, no queda nada a medias.
     *
     * @param salida carpeta de las comparaciones (varias corridas) o de las figuras (una); puede ser {@code null}
     *               con una sola corrida
     * @param avisos se llena con las advertencias (por ejemplo, un calibracion.csv ignorado)
     * @return los archivos escritos
     */
    static List<Path> generar(List<Path> carpetas, List<String> etiquetas, Path salida, boolean demo, String escalaN,
            List<String> avisos) throws IOException {
        if (carpetas.isEmpty()) throw new IllegalArgumentException("falta la carpeta de la corrida");
        if (carpetas.size() > MAX_CORRIDAS) {
            throw new IllegalArgumentException("como máximo " + MAX_CORRIDAS + " corridas por gráfica (colores validados)");
        }
        if (etiquetas.size() > carpetas.size()) throw new IllegalArgumentException("hay más --etiqueta que carpetas");
        if (carpetas.size() > 1 && salida == null) {
            throw new IllegalArgumentException("con varias carpetas hace falta --salida para las comparaciones");
        }
        List<Medicion> ms = new ArrayList<>();
        for (int i = 0; i < carpetas.size(); i++) {
            String et = i < etiquetas.size() ? etiquetas.get(i) : etiquetaPorDefecto(carpetas.get(i));
            ms.add(Medicion.leer(carpetas.get(i), et, demo, avisos));
        }
        ejeN(ms.get(0).ns(), escalaN); // valida --escala-n antes de dibujar

        Map<Path, String> archivos = new LinkedHashMap<>();
        for (Medicion m : ms) {
            Path dir = ms.size() == 1 && salida != null ? salida : m.carpeta.resolve("graficas");
            archivos.put(nombre(dir, demo, "exactitud_vs_n.svg"), Grafica.svg(exactitudVsN(m, escalaN, demo)));
            archivos.put(nombre(dir, demo, "errores_vs_n.svg"), Grafica.svg(erroresVsN(m, escalaN, demo)));
            if (m.calibracion != null) {
                archivos.put(nombre(dir, demo, "roc.svg"), Grafica.svg(roc(List.of(m), demo)));
            } else {
                avisos.add(m.carpeta + ": sin calibracion.csv: no se dibuja la curva TAR contra FAR");
            }
            archivos.put(nombre(dir, demo, "tabla_informe.csv"), tablaInforme(m, demo));
            archivos.put(nombre(dir, demo, "verificacion.csv"), verificacion(List.of(m), demo));
        }
        if (ms.size() > 1) {
            archivos.put(nombre(salida, demo, "comparacion_balanceada_vs_n.svg"), Grafica.svg(
                    comparacion(ms, Evaluacion.BAL, "Exactitud balanceada contra n", escalaN, demo)));
            archivos.put(nombre(salida, demo, "comparacion_ic_vs_n.svg"), Grafica.svg(
                    comparacion(ms, Evaluacion.IC, "Identificación correcta contra n", escalaN, demo)));
            boolean todasConCalibracion = ms.stream().allMatch(m -> m.calibracion != null);
            if (todasConCalibracion) {
                archivos.put(nombre(salida, demo, "comparacion_roc.svg"), Grafica.svg(roc(ms, demo)));
            }
            archivos.put(nombre(salida, demo, "verificacion_d32.csv"), verificacion(ms, demo));
        }
        for (Path p : archivos.keySet()) Files.createDirectories(p.toAbsolutePath().getParent());
        for (Map.Entry<Path, String> e : archivos.entrySet()) Files.writeString(e.getKey(), e.getValue(), StandardCharsets.UTF_8);
        return new ArrayList<>(archivos.keySet());
    }

    // ---------------------------------------------------------------------------------- línea de órdenes

    public static void main(String[] args) {
        PrintStream salida = Principal.enCodificacionDeConsola(System.out, "stdout.encoding");
        PrintStream errores = Principal.enCodificacionDeConsola(System.err, "stderr.encoding");
        System.exit(ejecutar(args, salida, errores));
    }

    /** @return código de salida: 0 bien, 1 rechazada o con error, 2 mal uso */
    public static int ejecutar(String[] args, PrintStream salida, PrintStream errores) {
        List<Path> carpetas = new ArrayList<>();
        List<String> etiquetas = new ArrayList<>();
        Path destino = null;
        boolean demo = false;
        String escala = "auto";
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--ayuda", "-h", "--help" -> {
                    salida.print(AYUDA);
                    return 0;
                }
                case "--demo" -> demo = true;
                case "--salida", "--etiqueta", "--escala-n" -> {
                    if (i + 1 >= args.length) {
                        errores.println("error: " + a + " necesita un valor\n(--ayuda muestra las opciones)");
                        return 2;
                    }
                    String v = args[++i];
                    switch (a) {
                        case "--salida" -> destino = Path.of(v);
                        case "--etiqueta" -> etiquetas.add(v);
                        default -> escala = v;
                    }
                }
                default -> {
                    if (a.startsWith("--")) {
                        errores.println("error: opción desconocida: " + a + "\n(--ayuda muestra las opciones)");
                        return 2;
                    }
                    carpetas.add(Path.of(a));
                }
            }
        }
        if (carpetas.isEmpty()) {
            errores.println("error: falta la carpeta de la corrida\n(--ayuda muestra las opciones)");
            return 2;
        }
        try {
            List<String> avisos = new ArrayList<>();
            List<Path> escritos = generar(carpetas, etiquetas, destino, demo, escala, avisos);
            for (String av : avisos) errores.println("aviso: " + av);
            if (demo) errores.println("DEMO: figuras selladas; no son una medición y no van al informe.");
            for (Path p : escritos) salida.println(p);
            return 0;
        } catch (IllegalArgumentException | IOException e) {
            errores.println("error: " + e.getMessage());
            return 1;
        }
    }
}
