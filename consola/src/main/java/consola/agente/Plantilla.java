package consola.agente;

import consola.protocolo.Mensaje;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Línea de comando de un rol: tokens separados por espacios (con comillas dobles para agrupar) con marcadores
 * {@code {nombre}}. Marcadores propios: {@code java}, {@code sep}, {@code rol}, {@code pc}, {@code algoritmo},
 * {@code corrida}, {@code datos}; los demás vienen de {@code var.<nombre>} del archivo del agente. El token
 * {@code {args}} completo se reemplaza por los argumentos extra que pida la consola: sin él, la plantilla no
 * acepta argumentos extra (así la consola no puede añadir banderas a un rol que no lo prevé).
 *
 * <p>No se usa un intérprete de comandos: los tokens van tal cual a {@code ProcessBuilder}, sin expansión ni
 * inyección posible por los valores sustituidos.
 */
public final class Plantilla {
    private static final Pattern MARCADOR = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)}");
    public static final Set<String> PROPIOS = Set.of("java", "sep", "rol", "pc", "algoritmo", "corrida", "datos");

    private final List<String> tokens;
    private final boolean aceptaArgs;

    private Plantilla(List<String> tokens, boolean aceptaArgs) {
        this.tokens = tokens;
        this.aceptaArgs = aceptaArgs;
    }

    public boolean aceptaArgs() {
        return aceptaArgs;
    }

    /** Parte la línea en tokens y valida los marcadores contra {@code variables} (nombres de {@code var.*}). */
    public static Plantilla analizar(String linea, Set<String> variables) {
        List<String> tokens = tokenizar(linea);
        if (tokens.isEmpty()) throw new IllegalArgumentException("comando vacío");
        boolean args = false;
        for (String t : tokens) {
            if (t.equals("{args}")) {
                args = true;
                continue;
            }
            Matcher m = MARCADOR.matcher(t);
            while (m.find()) {
                String n = m.group(1);
                if (n.equals("args")) throw new IllegalArgumentException("{args} debe ir solo, como un token completo");
                if (!PROPIOS.contains(n) && !variables.contains(n))
                    throw new IllegalArgumentException("marcador desconocido {" + n + "}");
            }
        }
        return new Plantilla(tokens, args);
    }

    /** Tokens con comillas dobles para agrupar; sin escapes. */
    static List<String> tokenizar(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean enComillas = false, hay = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') {
                enComillas = !enComillas;
                hay = true;
            } else if (Character.isWhitespace(c) && !enComillas) {
                if (hay) out.add(cur.toString());
                cur.setLength(0);
                hay = false;
            } else {
                cur.append(c);
                hay = true;
            }
        }
        if (enComillas) throw new IllegalArgumentException("comillas sin cerrar");
        if (hay) out.add(cur.toString());
        return out;
    }

    /** Línea de comando final. {@code valores} trae los propios y los {@code var.*}. */
    public List<String> expandir(Map<String, String> valores, List<String> argsExtra) throws ErrorAgente {
        if (!argsExtra.isEmpty() && !aceptaArgs)
            throw new ErrorAgente(Mensaje.Error.MAL_FORMADA, "este rol no acepta argumentos extra (su plantilla no tiene {args})");
        List<String> out = new ArrayList<>();
        for (String t : tokens) {
            if (t.equals("{args}")) {
                out.addAll(argsExtra);
                continue;
            }
            Matcher m = MARCADOR.matcher(t);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String n = m.group(1);
                String v = valores.get(n);
                if (v == null || (v.isEmpty() && (n.equals("algoritmo") || n.equals("corrida"))))
                    throw new ErrorAgente(Mensaje.Error.MAL_FORMADA, "falta el valor de {" + n + "}");
                m.appendReplacement(sb, Matcher.quoteReplacement(v));
            }
            m.appendTail(sb);
            out.add(sb.toString());
        }
        return out;
    }
}
