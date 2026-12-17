package vigia.nucleo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Una foto de una cámara del sistema para el alta: {@code GET /shot.jpg} (camara-web-cpp, D-28) escrito a mano sobre
 * un socket, HTTP/1.0 y sin bibliotecas. La URL es la del catálogo ({@code http://ip:puerto/video} o
 * {@code /shot.jpg}); de ella solo se usan el host y el puerto.
 *
 * <p>Hilos: ninguno propio; bloquea al que llama (nunca el de la interfaz).
 */
public final class FotoCamara {
    /** Una foto de alta no pasa de esto (interfaces.md §2.4); una instantánea de 640×480 mide unos 30 KB. */
    static final int MAX_BYTES = 4 * 1024 * 1024;

    private FotoCamara() {}

    /** Host y puerto de una URL {@code http://host[:puerto][/…]}. */
    static Object[] hostPuerto(String url) throws IOException {
        String u = url.trim();
        if (!u.regionMatches(true, 0, "http://", 0, 7)) throw new IOException("la cámara no es http://: " + url);
        u = u.substring(7);
        int barra = u.indexOf('/');
        String hp = barra < 0 ? u : u.substring(0, barra);
        int dp = hp.lastIndexOf(':');
        if (hp.isEmpty() || dp == 0) throw new IOException("URL de cámara sin host: " + url);
        try {
            int puerto = dp < 0 ? 80 : Integer.parseInt(hp.substring(dp + 1));
            if (puerto < 1 || puerto > 65535) throw new NumberFormatException();
            return new Object[] {dp < 0 ? hp : hp.substring(0, dp), puerto};
        } catch (NumberFormatException e) {
            throw new IOException("puerto inválido en " + url);
        }
    }

    /** Pide {@code /shot.jpg} a la cámara de {@code url} y devuelve el JPEG. */
    public static byte[] tomar(String url, int plazoMs) throws IOException {
        Object[] hp = hostPuerto(url);
        String host = (String) hp[0];
        int puerto = (Integer) hp[1];
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, puerto), plazoMs);
            s.setSoTimeout(plazoMs);
            OutputStream out = s.getOutputStream();
            out.write(("GET /shot.jpg HTTP/1.0\r\nHost: " + host + ":" + puerto + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream todo = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            for (int n; (n = in.read(b)) > 0;) {
                todo.write(b, 0, n);
                if (todo.size() > MAX_BYTES) throw new IOException("la respuesta de la cámara es demasiado grande");
            }
            return cuerpo(todo.toByteArray());
        }
    }

    /** Separa la cabecera de la respuesta; exige {@code 200} y un cuerpo que empiece como JPEG. */
    static byte[] cuerpo(byte[] r) throws IOException {
        int fin = -1;
        for (int k = 0; k + 3 < r.length; k++) {
            if (r[k] == '\r' && r[k + 1] == '\n' && r[k + 2] == '\r' && r[k + 3] == '\n') {
                fin = k + 4;
                break;
            }
        }
        if (fin < 0) throw new IOException("respuesta de la cámara sin cabecera HTTP");
        String cab = new String(r, 0, fin, StandardCharsets.ISO_8859_1);
        String primera = cab.substring(0, cab.indexOf('\r'));
        if (!primera.matches("HTTP/1\\.[01] 200( .*)?")) throw new IOException("la cámara respondió «" + primera + "»");
        if (r.length - fin < 2 || (r[fin] & 0xFF) != 0xFF || (r[fin + 1] & 0xFF) != 0xD8) {
            throw new IOException("la cámara no devolvió un JPEG");
        }
        byte[] jpeg = new byte[r.length - fin];
        System.arraycopy(r, fin, jpeg, 0, jpeg.length);
        return jpeg;
    }
}
