package exactitudn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Dibuja gráficas de líneas como SVG autocontenido (16:9, 1280x720: tamaño de diapositiva). Solo
 * {@code java.base}: el SVG se arma como texto, sin AWT, así que corre igual sin pantalla y en Windows.
 *
 * <ul>
 *   <li>Sin fuentes externas: pila de fuentes del sistema. Fondo blanco explícito, para que quede igual pegada en
 *       el PDF del informe o en una diapositiva.</li>
 *   <li>Colores: las seis primeras ranuras categóricas, en orden fijo. {@code #0072B2, #D55E00, #009E73, #6a4ce2,
 *       #b0306a, #8c6a00} pasan los seis controles de {@code validate_palette.js} (modo claro, pares
 *       adyacentes): separación CVD >= 10.7, separación normal >= 20.4, contraste >= 3:1. Además cada serie
 *       tiene su forma de marca, así que no se distingue solo por el color.</li>
 *   <li>Cada punto lleva un {@code <title>}: el navegador lo muestra al pasar el ratón.</li>
 *   <li>Con {@code demo} la figura sale sellada: franja roja, título con "DEMO" y marca de agua. Es lo que
 *       impide confundir una prueba con un resultado.</li>
 * </ul>
 */
final class Grafica {
    private Grafica() {}

    static final int ANCHO = 1280;
    static final int ALTO = 720;
    static final double IZQ = 120;
    static final double DER = 1240;
    /** Máximo de series: son las ranuras de color validadas. */
    static final int MAX_SERIES = 6;

    static final String[] COLORES = {"#0072B2", "#D55E00", "#009E73", "#6a4ce2", "#b0306a", "#8c6a00"};
    private static final String FONDO = "#ffffff";
    private static final String TEXTO = "#1a1a1a";
    private static final String TEXTO_2 = "#595959";
    private static final String REJILLA = "#e6e6e6";
    private static final String EJE = "#8c8c8c";
    private static final String ROJO_DEMO = "#b00020";
    private static final String FUENTE = "'DejaVu Sans', 'Segoe UI', Verdana, Arial, Helvetica, sans-serif";

    /** Eje con su escala (lineal o logarítmica) y las marcas que se rotulan. */
    static final class Eje {
        final double min;
        final double max;
        final boolean log;
        final double[] valores;
        final String[] textos;
        final String titulo;

        Eje(double min, double max, boolean log, double[] valores, String[] textos, String titulo) {
            if (!(max > min) || (log && !(min > 0))) {
                throw new IllegalArgumentException("eje inválido: " + min + " a " + max + (log ? " (log)" : ""));
            }
            this.min = min;
            this.max = max;
            this.log = log;
            this.valores = valores;
            this.textos = textos;
            this.titulo = titulo;
        }

        /** Posición de {@code v} como fracción del eje (0 en {@link #min}, 1 en {@link #max}). */
        double fraccion(double v) {
            if (log) return (Math.log10(v) - Math.log10(min)) / (Math.log10(max) - Math.log10(min));
            return (v - min) / (max - min);
        }

        /** Eje lineal con marcas redondas. Con {@code redondearMax}, el máximo sube hasta la marca siguiente. */
        static Eje lineal(double min, double max, boolean redondearMax, String titulo) {
            double paso = pasoRedondo((max - min) / 5);
            if (redondearMax) max = Math.ceil(max / paso - 1e-9) * paso;
            List<Double> v = new ArrayList<>();
            // "+ 0.0" convierte -0.0 en 0.0 (ceil de un negativo diminuto).
            for (double x = Math.ceil(min / paso - 1e-9) * paso + 0.0; x <= max + paso * 1e-9; x += paso) v.add(x);
            int decimales = Math.max(0, (int) -Math.floor(Math.log10(paso) + 1e-9));
            double[] valores = new double[v.size()];
            String[] textos = new String[v.size()];
            for (int i = 0; i < valores.length; i++) {
                valores[i] = v.get(i);
                textos[i] = numero(valores[i], decimales);
            }
            return new Eje(min, max, false, valores, textos, titulo);
        }

        static Eje conMarcas(double min, double max, boolean log, double[] valores, String[] textos, String titulo) {
            return new Eje(min, max, log, valores, textos, titulo);
        }
    }

    /** Un punto de una serie. {@code err} es la desviación (en unidades de y; NaN si no hay). */
    record Punto(double x, double y, double err, String ayuda) {}

    /**
     * @param linea une los puntos con una línea
     * @param marcas dibuja la marca de la serie en cada punto
     * @param banda sombrea y ± err
     */
    record Serie(String nombre, List<Punto> puntos, boolean linea, boolean marcas, boolean banda) {}

    record Dibujo(String titulo, List<String> subtitulo, Eje x, Eje y, List<Serie> series, List<String> pie,
            boolean demo, String descripcion) {}

    // ---------------------------------------------------------------------------------- utilidades

    private static String f(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    /** Número con {@code decimales} decimales fijos, sin "-0". */
    static String numero(double v, int decimales) {
        String s = String.format(Locale.ROOT, "%." + decimales + "f", v);
        return s.matches("-0(\\.0+)?") ? s.substring(1) : s;
    }

    static String esc(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&apos;");
                default -> {
                    // Los caracteres de control no son legales en XML 1.0.
                    if (c >= 0x20 || c == '\t') b.append(c);
                }
            }
        }
        return b.toString();
    }

    /** 1, 2 o 5 por una potencia de diez, el primero que sea al menos {@code crudo}. */
    static double pasoRedondo(double crudo) {
        if (!(crudo > 0)) throw new IllegalArgumentException("rango vacío");
        double mag = Math.pow(10, Math.floor(Math.log10(crudo)));
        double r = crudo / mag;
        return (r <= 1 ? 1 : r <= 2 ? 2 : r <= 5 ? 5 : 10) * mag;
    }

    /** Ancho aproximado de un texto; sobreestima un poco para que nada se encime. */
    private static double ancho(String s, double tam) {
        return s.length() * tam * 0.56;
    }

    // ---------------------------------------------------------------------------------- geometría

    private static final double LINEA_SUBTITULO = 26;
    private static final double LINEA_PIE = 19;
    private static final double FILA_LEYENDA = 34;

    private static double franja(Dibujo d) {
        return d.demo() ? 34 : 0;
    }

    /** Filas de la leyenda: cada fila es la lista de series que caben en el ancho útil. */
    private static List<List<Integer>> filasDeLeyenda(Dibujo d) {
        List<List<Integer>> filas = new ArrayList<>();
        if (d.series().size() < 2) return filas;
        double x = 0;
        List<Integer> fila = new ArrayList<>();
        for (int i = 0; i < d.series().size(); i++) {
            double w = 28 + 10 + ancho(d.series().get(i).nombre(), 20) + 34;
            if (!fila.isEmpty() && x + w > DER - IZQ) {
                filas.add(fila);
                fila = new ArrayList<>();
                x = 0;
            }
            fila.add(i);
            x += w;
        }
        filas.add(fila);
        return filas;
    }

    /** Área de datos: {izquierda, arriba, derecha, abajo}. */
    static double[] plano(Dibujo d) {
        double dy = franja(d);
        double fin = 86 + dy + LINEA_SUBTITULO * (d.subtitulo().size() - 1) + 14;
        int filas = filasDeLeyenda(d).size();
        if (filas > 0) fin += FILA_LEYENDA * filas + 4;
        double arriba = fin + 22;
        double primeraDelPie = ALTO - 14 - LINEA_PIE * (d.pie().size() - 1);
        double abajo = primeraDelPie - LINEA_PIE - 20 - 40 - 34;
        return new double[] {IZQ, arriba, DER, abajo};
    }

    // ---------------------------------------------------------------------------------- marcas

    private static String marca(int forma, double x, double y, String color) {
        String relleno = " fill=\"" + color + "\" stroke=\"" + FONDO + "\" stroke-width=\"2\" stroke-linejoin=\"round\"";
        return switch (forma % 6) {
            case 0 -> "<circle cx=\"" + f(x) + "\" cy=\"" + f(y) + "\" r=\"6.5\"" + relleno + "/>";
            case 1 -> "<rect x=\"" + f(x - 6) + "\" y=\"" + f(y - 6) + "\" width=\"12\" height=\"12\"" + relleno + "/>";
            case 2 -> poligono(relleno, x, y - 8, x + 8, y + 6.5, x - 8, y + 6.5);
            case 3 -> poligono(relleno, x, y - 9, x + 9, y, x, y + 9, x - 9, y);
            case 4 -> poligono(relleno, x - 8, y - 6.5, x + 8, y - 6.5, x, y + 8);
            default -> poligono(relleno, x - 4, y - 7, x + 4, y - 7, x + 8, y, x + 4, y + 7, x - 4, y + 7, x - 8, y);
        };
    }

    private static String poligono(String atributos, double... xy) {
        StringBuilder p = new StringBuilder("<polygon points=\"");
        for (int i = 0; i < xy.length; i += 2) p.append(i > 0 ? " " : "").append(f(xy[i])).append(',').append(f(xy[i + 1]));
        return p.append('"').append(atributos).append("/>").toString();
    }

    // ---------------------------------------------------------------------------------- dibujo

    static String svg(Dibujo d) {
        if (d.series().isEmpty()) throw new IllegalArgumentException("una gráfica sin series");
        if (d.series().size() > MAX_SERIES) {
            throw new IllegalArgumentException("como máximo " + MAX_SERIES + " series por gráfica (colores validados): "
                    + d.series().size());
        }
        double[] pl = plano(d);
        double izq = pl[0];
        double arriba = pl[1];
        double der = pl[2];
        double abajo = pl[3];
        if (abajo - arriba < 120) throw new IllegalArgumentException("no cabe el área de datos: demasiadas líneas de texto");
        double dy = franja(d);
        String titulo = (d.demo() ? "DEMO · " : "") + d.titulo();

        StringBuilder s = new StringBuilder(16 * 1024);
        s.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        s.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ").append(ANCHO).append(' ').append(ALTO)
                .append("\" width=\"").append(ANCHO).append("\" height=\"").append(ALTO)
                .append("\" role=\"img\" aria-labelledby=\"tit des\" font-family=\"").append(FUENTE).append("\">\n");
        s.append("<title id=\"tit\">").append(esc(titulo)).append("</title>\n");
        s.append("<desc id=\"des\">").append(esc((d.demo() ? "DEMO, datos sintéticos, no es un resultado. " : "")
                + d.descripcion())).append("</desc>\n");
        s.append("<rect width=\"").append(ANCHO).append("\" height=\"").append(ALTO).append("\" fill=\"").append(FONDO)
                .append("\"/>\n");
        s.append("<clipPath id=\"area\"><rect x=\"").append(f(izq)).append("\" y=\"").append(f(arriba))
                .append("\" width=\"").append(f(der - izq)).append("\" height=\"").append(f(abajo - arriba))
                .append("\"/></clipPath>\n");

        if (d.demo()) {
            s.append("<rect width=\"").append(ANCHO).append("\" height=\"30\" fill=\"").append(ROJO_DEMO).append("\"/>\n");
            s.append("<text x=\"").append(ANCHO / 2).append("\" y=\"22\" text-anchor=\"middle\" font-size=\"18\" "
                    + "font-weight=\"700\" fill=\"#ffffff\">DEMO · DATOS SINTÉTICOS · NO ES UN RESULTADO · "
                    + "NO USAR EN EL INFORME</text>\n");
        }
        s.append("<text x=\"").append(f(izq)).append("\" y=\"").append(f(52 + dy)).append("\" font-size=\"32\" "
                + "font-weight=\"700\" fill=\"").append(TEXTO).append("\">").append(esc(titulo)).append("</text>\n");
        for (int i = 0; i < d.subtitulo().size(); i++) {
            s.append("<text x=\"").append(f(izq)).append("\" y=\"").append(f(86 + dy + LINEA_SUBTITULO * i))
                    .append("\" font-size=\"20\" fill=\"").append(TEXTO_2).append("\">")
                    .append(esc(d.subtitulo().get(i))).append("</text>\n");
        }

        // Rejilla horizontal y marcas del eje y.
        for (int i = 0; i < d.y().valores.length; i++) {
            double py = abajo - d.y().fraccion(d.y().valores[i]) * (abajo - arriba);
            if (py < arriba - 0.5 || py > abajo + 0.5) continue;
            s.append("<line x1=\"").append(f(izq)).append("\" x2=\"").append(f(der)).append("\" y1=\"").append(f(py))
                    .append("\" y2=\"").append(f(py)).append("\" stroke=\"").append(REJILLA).append("\" stroke-width=\"1\"/>\n");
            s.append("<text x=\"").append(f(izq - 12)).append("\" y=\"").append(f(py + 7)).append("\" font-size=\"20\" "
                    + "text-anchor=\"end\" fill=\"").append(TEXTO_2).append("\">").append(esc(d.y().textos[i]))
                    .append("</text>\n");
        }
        // Ejes y marcas del eje x.
        s.append("<line x1=\"").append(f(izq)).append("\" x2=\"").append(f(der)).append("\" y1=\"").append(f(abajo))
                .append("\" y2=\"").append(f(abajo)).append("\" stroke=\"").append(EJE).append("\" stroke-width=\"1\"/>\n");
        s.append("<line x1=\"").append(f(izq)).append("\" x2=\"").append(f(izq)).append("\" y1=\"").append(f(arriba))
                .append("\" y2=\"").append(f(abajo)).append("\" stroke=\"").append(EJE).append("\" stroke-width=\"1\"/>\n");
        for (int i = 0; i < d.x().valores.length; i++) {
            double px = izq + d.x().fraccion(d.x().valores[i]) * (der - izq);
            if (px < izq - 0.5 || px > der + 0.5) continue;
            s.append("<line x1=\"").append(f(px)).append("\" x2=\"").append(f(px)).append("\" y1=\"").append(f(abajo))
                    .append("\" y2=\"").append(f(abajo + 7)).append("\" stroke=\"").append(EJE)
                    .append("\" stroke-width=\"1\"/>\n");
            s.append("<text x=\"").append(f(px)).append("\" y=\"").append(f(abajo + 31)).append("\" font-size=\"20\" "
                    + "text-anchor=\"middle\" fill=\"").append(TEXTO_2).append("\">").append(esc(d.x().textos[i]))
                    .append("</text>\n");
        }
        s.append("<text x=\"").append(f((izq + der) / 2)).append("\" y=\"").append(f(abajo + 72)).append("\" "
                + "font-size=\"22\" text-anchor=\"middle\" fill=\"").append(TEXTO).append("\">")
                .append(esc(d.x().titulo)).append("</text>\n");
        double centroY = (arriba + abajo) / 2;
        s.append("<text transform=\"translate(34 ").append(f(centroY)).append(") rotate(-90)\" font-size=\"22\" "
                + "text-anchor=\"middle\" fill=\"").append(TEXTO).append("\">").append(esc(d.y().titulo))
                .append("</text>\n");

        // Series: primero las bandas, luego las líneas y al final las marcas (quedan arriba).
        for (int i = 0; i < d.series().size(); i++) {
            Serie se = d.series().get(i);
            String color = COLORES[i];
            if (se.banda()) banda(s, se, color, d, pl);
        }
        for (int i = 0; i < d.series().size(); i++) {
            Serie se = d.series().get(i);
            if (se.linea() && se.puntos().size() > 1) {
                StringBuilder p = new StringBuilder();
                for (int j = 0; j < se.puntos().size(); j++) {
                    Punto q = se.puntos().get(j);
                    p.append(j == 0 ? "M" : " L").append(f(X(d, pl, q.x()))).append(' ').append(f(Y(d, pl, q.y())));
                }
                s.append("<path d=\"").append(p).append("\" fill=\"none\" stroke=\"").append(COLORES[i])
                        .append("\" stroke-width=\"3\" stroke-linejoin=\"round\" stroke-linecap=\"round\" "
                                + "clip-path=\"url(#area)\"><title>").append(esc(se.nombre())).append("</title></path>\n");
            }
        }
        for (int i = 0; i < d.series().size(); i++) {
            Serie se = d.series().get(i);
            for (Punto q : se.puntos()) {
                double px = X(d, pl, q.x());
                double py = Y(d, pl, q.y());
                if (se.marcas()) s.append(marca(i, px, py, COLORES[i])).append('\n');
                if (q.ayuda() != null) {
                    // Blanco de 14 px alrededor de la marca: más fácil de apuntar que la marca sola.
                    s.append("<circle cx=\"").append(f(px)).append("\" cy=\"").append(f(py)).append("\" r=\"14\" "
                            + "fill=\"#ffffff\" fill-opacity=\"0\"><title>").append(esc(q.ayuda()))
                            .append("</title></circle>\n");
                }
            }
        }

        // Leyenda (con 2 o más series): llave de línea y marca, y el nombre en el color del texto.
        List<List<Integer>> filas = filasDeLeyenda(d);
        double yLey = 86 + dy + LINEA_SUBTITULO * (d.subtitulo().size() - 1) + 14 + FILA_LEYENDA / 2 + 4;
        for (List<Integer> fila : filas) {
            double x = izq;
            for (int i : fila) {
                Serie se = d.series().get(i);
                if (se.linea()) {
                    s.append("<line x1=\"").append(f(x)).append("\" x2=\"").append(f(x + 28)).append("\" y1=\"")
                            .append(f(yLey)).append("\" y2=\"").append(f(yLey)).append("\" stroke=\"").append(COLORES[i])
                            .append("\" stroke-width=\"3\" stroke-linecap=\"round\"/>\n");
                }
                if (se.marcas()) s.append(marca(i, x + 14, yLey, COLORES[i])).append('\n');
                s.append("<text x=\"").append(f(x + 38)).append("\" y=\"").append(f(yLey + 7))
                        .append("\" font-size=\"20\" fill=\"").append(TEXTO).append("\">").append(esc(se.nombre()))
                        .append("</text>\n");
                x += 28 + 10 + ancho(se.nombre(), 20) + 34;
            }
            yLey += FILA_LEYENDA;
        }

        // Pie: de dónde salen los números.
        double primera = ALTO - 14 - LINEA_PIE * (d.pie().size() - 1);
        for (int i = 0; i < d.pie().size(); i++) {
            s.append("<text x=\"").append(f(izq)).append("\" y=\"").append(f(primera + LINEA_PIE * i))
                    .append("\" font-size=\"15\" fill=\"").append(TEXTO_2).append("\">").append(esc(d.pie().get(i)))
                    .append("</text>\n");
        }

        if (d.demo()) {
            double cx = (izq + der) / 2;
            double cy = (arriba + abajo) / 2;
            s.append("<g transform=\"translate(").append(f(cx)).append(' ').append(f(cy)).append(") rotate(-18)\" "
                    + "text-anchor=\"middle\" fill=\"").append(ROJO_DEMO).append("\" fill-opacity=\"0.14\" "
                    + "pointer-events=\"none\" font-weight=\"700\"><text y=\"20\" font-size=\"150\">DEMO</text>"
                    + "<text y=\"80\" font-size=\"44\">DATOS SINTÉTICOS</text></g>\n");
        }
        return s.append("</svg>\n").toString();
    }

    private static double X(Dibujo d, double[] pl, double x) {
        return pl[0] + d.x().fraccion(x) * (pl[2] - pl[0]);
    }

    private static double Y(Dibujo d, double[] pl, double y) {
        return pl[3] - d.y().fraccion(y) * (pl[3] - pl[1]);
    }

    /** Sombrea y ± err (recortado al eje); con un solo punto, una barra de error vertical. */
    private static void banda(StringBuilder s, Serie se, String color, Dibujo d, double[] pl) {
        List<Punto> p = new ArrayList<>();
        for (Punto q : se.puntos()) if (!Double.isNaN(q.err())) p.add(q);
        if (p.isEmpty()) return;
        double ymin = d.y().min;
        double ymax = d.y().max;
        if (p.size() == 1) {
            Punto q = p.get(0);
            double x = X(d, pl, q.x());
            s.append("<line x1=\"").append(f(x)).append("\" x2=\"").append(f(x)).append("\" y1=\"")
                    .append(f(Y(d, pl, Math.min(ymax, q.y() + q.err())))).append("\" y2=\"")
                    .append(f(Y(d, pl, Math.max(ymin, q.y() - q.err())))).append("\" stroke=\"").append(color)
                    .append("\" stroke-width=\"2\"/>\n");
            return;
        }
        StringBuilder pts = new StringBuilder();
        for (Punto q : p) {
            pts.append(f(X(d, pl, q.x()))).append(',').append(f(Y(d, pl, Math.min(ymax, q.y() + q.err())))).append(' ');
        }
        for (int i = p.size() - 1; i >= 0; i--) {
            Punto q = p.get(i);
            pts.append(f(X(d, pl, q.x()))).append(',').append(f(Y(d, pl, Math.max(ymin, q.y() - q.err()))))
                    .append(i > 0 ? " " : "");
        }
        s.append("<polygon points=\"").append(pts).append("\" fill=\"").append(color)
                .append("\" fill-opacity=\"0.13\" clip-path=\"url(#area)\"/>\n");
    }
}
