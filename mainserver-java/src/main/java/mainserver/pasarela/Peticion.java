package mainserver.pasarela;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Petición HTTP/1.1 ya analizada (docs/pasarela-web.md §3). El cuerpo no se lee aquí. */
final class Peticion {
    static final int MAX_CABECERA = 8192;

    final String metodo;
    final String ruta;      // sin la consulta, tal cual llegó (con %xx)
    final String consulta;  // después de «?», o ""
    final Map<String, String> cabeceras; // nombres en minúscula
    final long contentLength; // -1 si no vino
    final boolean transferEncoding;
    /** true cuando el cuerpo ya se consumió (o no había). */
    boolean cuerpoLeido;

    private Peticion(String metodo, String ruta, String consulta, Map<String, String> cabeceras,
                     long contentLength, boolean transferEncoding) {
        this.metodo = metodo;
        this.ruta = ruta;
        this.consulta = consulta;
        this.cabeceras = cabeceras;
        this.contentLength = contentLength;
        this.transferEncoding = transferEncoding;
        this.cuerpoLeido = contentLength <= 0;
    }

    String cabecera(String nombre) {
        return cabeceras.get(nombre.toLowerCase(Locale.ROOT));
    }

    /**
     * Lee línea de petición y cabeceras (hasta la línea vacía). Lanza {@link EOFException} si la conexión se
     * cerró antes de empezar o a la mitad, y {@link HttpError} si la petición no es válida.
     */
    static Peticion leer(InputStream in) throws IOException, HttpError {
        byte[] head = new byte[MAX_CABECERA];
        int n = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            if (n == MAX_CABECERA) throw new HttpError(431, "cabeceras demasiado largas");
            head[n++] = (byte) b;
            if (n >= 4 && head[n - 1] == '\n' && head[n - 2] == '\r' && head[n - 3] == '\n' && head[n - 4] == '\r') break;
        }
        String texto = new String(head, 0, n - 4, StandardCharsets.ISO_8859_1);
        String[] lineas = texto.split("\r\n", -1);
        String[] rl = lineas[0].split(" ", -1);
        if (rl.length != 3 || rl[0].isEmpty() || rl[1].isEmpty()) throw new HttpError(400, "línea de petición mal formada");
        if (!rl[2].equals("HTTP/1.1")) throw new HttpError(400, "solo HTTP/1.1");
        Map<String, String> cab = new HashMap<>();
        for (int i = 1; i < lineas.length; i++) {
            String l = lineas[i];
            int c = l.indexOf(':');
            if (c < 1 || l.charAt(0) == ' ' || l.charAt(0) == '\t') throw new HttpError(400, "cabecera mal formada");
            String nombre = l.substring(0, c);
            if (nombre.indexOf(' ') >= 0 || nombre.indexOf('\t') >= 0) throw new HttpError(400, "cabecera mal formada");
            String valor = l.substring(c + 1).trim();
            nombre = nombre.toLowerCase(Locale.ROOT);
            String previo = cab.put(nombre, valor);
            if (previo != null && nombre.equals("content-length") && !previo.equals(valor)) {
                throw new HttpError(400, "Content-Length repetido");
            }
        }
        long cl = -1;
        String v = cab.get("content-length");
        if (v != null) {
            if (v.isEmpty() || v.length() > 18) throw new HttpError(400, "Content-Length inválido");
            for (int i = 0; i < v.length(); i++) {
                if (v.charAt(i) < '0' || v.charAt(i) > '9') throw new HttpError(400, "Content-Length inválido");
            }
            cl = Long.parseLong(v);
        }
        String target = rl[1];
        String ruta = target, consulta = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            ruta = target.substring(0, q);
            consulta = target.substring(q + 1);
        }
        // El método se valida después (405), pero la ruta debe empezar con «/».
        if (!ruta.startsWith("/")) throw new HttpError(400, "ruta mal formada");
        return new Peticion(rl[0], ruta, consulta, cab, cl, cab.containsKey("transfer-encoding"));
    }
}
