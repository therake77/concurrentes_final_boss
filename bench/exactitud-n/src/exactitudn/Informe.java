package exactitudn;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Salidas: CSV (punto decimal, para graficar) y un resumen legible. */
final class Informe {
    private Informe() {}

    private static String f(String formato, Object... args) {
        return String.format(Locale.ROOT, formato, args);
    }

    private static String cabeceraMetricas() {
        StringBuilder s = new StringBuilder();
        for (String n : Evaluacion.NOMBRES) s.append(',').append(n).append("_media,").append(n).append("_desv");
        return s.toString();
    }

    private static String columnas(Evaluacion.Resultado r, int iN, int iTau) {
        StringBuilder s = new StringBuilder();
        for (int m = 0; m < Evaluacion.METRICAS; m++) {
            s.append(f(",%.6f,%.6f", r.media(iN, iTau, m), r.desviacion(iN, iTau, m)));
        }
        return s.toString();
    }

    private static double media(int[] x) {
        double s = 0;
        for (int v : x) s += v;
        return s / x.length;
    }

    /**
     * La posición 0 de {@code r.taus} es el umbral principal; las demás son el barrido.
     */
    static void escribirCsv(Path carpeta, Evaluacion.Parametros p, Evaluacion.Resultado r,
            Calibracion.Pares pares) throws IOException {
        Files.createDirectories(carpeta);

        StringBuilder porN = new StringBuilder("n,k,tau,repeticiones,sondas_conocidas,sondas_desconocidas"
                + cabeceraMetricas() + "\n");
        StringBuilder barrido = new StringBuilder("n,k,tau,repeticiones" + cabeceraMetricas() + "\n");
        StringBuilder crudo = new StringBuilder("n,k,tau,repeticion,sondas_conocidas,sondas_desconocidas,"
                + String.join(",", Evaluacion.NOMBRES) + "\n");
        for (int iN = 0; iN < r.n.length; iN++) {
            porN.append(f("%d,%d,%.6f,%d,%.1f,%.1f", r.n[iN], p.k, r.taus[0], r.repeticiones(),
                    media(r.sondasConocidas[iN]), media(r.sondasDesconocidas[iN])))
                    .append(columnas(r, iN, 0)).append('\n');
            for (int t = 1; t < r.taus.length; t++) {
                barrido.append(f("%d,%d,%.6f,%d", r.n[iN], p.k, r.taus[t], r.repeticiones()))
                        .append(columnas(r, iN, t)).append('\n');
            }
            for (int rep = 0; rep < r.repeticiones(); rep++) {
                crudo.append(f("%d,%d,%.6f,%d,%d,%d", r.n[iN], p.k, r.taus[0], rep,
                        r.sondasConocidas[iN][rep], r.sondasDesconocidas[iN][rep]));
                for (double v : r.valor[iN][rep][0]) crudo.append(f(",%.6f", v));
                crudo.append('\n');
            }
        }
        Files.writeString(carpeta.resolve("metricas_por_n.csv"), porN, StandardCharsets.UTF_8);
        Files.writeString(carpeta.resolve("barrido_tau.csv"), barrido, StandardCharsets.UTF_8);
        Files.writeString(carpeta.resolve("repeticiones.csv"), crudo, StandardCharsets.UTF_8);

        if (pares != null) {
            StringBuilder cal = new StringBuilder("tau,tar,far,exactitud\n");
            for (int t = 1; t < r.taus.length; t++) {
                Calibracion.Punto q = Calibracion.en(pares, r.taus[t]);
                cal.append(f("%.6f,%.6f,%.6f,%.6f%n", q.tau(), q.tar(), q.far(), q.exactitud()).replace("\r", ""));
            }
            Files.writeString(carpeta.resolve("calibracion.csv"), cal, StandardCharsets.UTF_8);
        }
    }

    private static String pct(Evaluacion.Resultado r, int iN, int metrica) {
        return f("%5.1f ±%4.1f", 100 * r.media(iN, 0, metrica), 100 * r.desviacion(iN, 0, metrica));
    }

    private static String punto(Calibracion.Punto q) {
        return q == null ? "no alcanzable"
                : f("tau = %.4f   TAR = %5.1f %%   FAR = %5.2f %%", q.tau(), 100 * q.tar(), 100 * q.far());
    }

    static String resumen(String origen, Conjunto c, Evaluacion.Parametros p, Evaluacion.Resultado r,
            Calibracion.Pares pares, Calibracion.Resultado cal, String origenTau) {
        StringBuilder s = new StringBuilder();
        s.append("EXACTITUD CONTRA n (tamaño de la galería)\n");
        s.append(origen);
        s.append(f("Datos: %d identidades, %d fotos%n", c.identidades(), c.totalFotos()));
        s.append(f("k = %d fotos de alta, %d repeticiones, semilla %d, %d identidades desconocidas%n",
                p.k, r.repeticiones(), p.semilla, r.desconocidos));
        if (r.nOmitidos.length > 0) {
            s.append("Omitidos por falta de datos: n =");
            for (int n : r.nOmitidos) s.append(' ').append(n);
            s.append('\n');
        }
        if (cal != null) {
            s.append(f("%nCalibración con pares de fotos (%d de la misma persona, %d de personas distintas)%n",
                    pares.mismos().length, pares.distintos().length));
            s.append("  mejor exactitud  ").append(punto(cal.mejor()))
                    .append(f("   exactitud = %.1f %%%n", 100 * cal.mejor().exactitud()));
            s.append("  EER              ").append(punto(cal.eer()))
                    .append(f("   EER = %.2f %%%n", 100 * cal.eer().error()));
            s.append("  FAR <= 1 %       ").append(punto(cal.far1())).append('\n');
            s.append("  FAR <= 0.1 %     ").append(punto(cal.far01())).append('\n');
            s.append(f("  AUC = %.4f%n", cal.auc()));
        }
        s.append(f("%nResultados con tau = %.4f (%s). Porcentajes: media ± desviación entre repeticiones.%n",
                r.taus[0], origenTau));
        s.append("    n | ident. correcta |   confusión | falso rechazo | falsa aceptac. |     rango 1 |  balanceada "
                + "| sondas con./desc.\n");
        for (int i = 0; i < r.n.length; i++) {
            s.append(f("%5d |     %s | %s |   %s |    %s | %s | %s | %.0f / %.0f%n", r.n[i],
                    pct(r, i, Evaluacion.IC), pct(r, i, Evaluacion.CONF), pct(r, i, Evaluacion.FR),
                    pct(r, i, Evaluacion.FA), pct(r, i, Evaluacion.RANGO1), pct(r, i, Evaluacion.BAL),
                    media(r.sondasConocidas[i]), media(r.sondasDesconocidas[i])));
        }
        if (r.taus.length > 1) {
            s.append("\nBarrido: tau con la mayor exactitud balanceada media para cada n\n");
            s.append("    n |    tau | ident. correcta | falsa aceptac. | balanceada\n");
            for (int i = 0; i < r.n.length; i++) {
                int mejor = 1;
                for (int t = 2; t < r.taus.length; t++) {
                    if (r.media(i, t, Evaluacion.BAL) > r.media(i, mejor, Evaluacion.BAL)) mejor = t;
                }
                s.append(f("%5d | %6.3f |          %5.1f %% |        %5.1f %% |    %5.1f %%%n", r.n[i], r.taus[mejor],
                        100 * r.media(i, mejor, Evaluacion.IC), 100 * r.media(i, mejor, Evaluacion.FA),
                        100 * r.media(i, mejor, Evaluacion.BAL)));
            }
        }
        s.append("\nDefiniciones: ident. correcta, confusión y falso rechazo son fracciones de las sondas conocidas\n"
                + "(suman 100 %); falsa aceptación es la fracción de sondas desconocidas aceptadas como alguien de la\n"
                + "galería; rango 1 ignora el umbral; balanceada = (ident. correcta + 100 % - falsa aceptación) / 2.\n");
        return s.toString().replace("\r", "");
    }
}
