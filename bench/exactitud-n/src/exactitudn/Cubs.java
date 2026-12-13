package exactitudn;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Dataset CUBS v1 ({@code interfaces.md} §7.5), solo la variante de embeddings:
 * {@code "CUBS"}, {@code int32} version = 1, tipoModelo = 2, alto = 64, ancho = 64, nClases, nMuestras y
 * por muestra {@code int32 etiqueta} + 4096 píxeles en gris. La etiqueta es la identidad.
 */
public final class Cubs {
    private static final int CABECERA = 4 + 6 * 4;
    private static final int TIPO_EMBEDDINGS = 2;
    private static final int LADO = 64;
    private static final int POR_MUESTRA = 4 + LADO * LADO;

    public final int nClases;
    public final int[] etiquetas;
    public final List<byte[]> recortes;
    /** SHA-256 del archivo completo; identifica al dataset en el caché de vectores. */
    public final byte[] sha;

    private Cubs(int nClases, int[] etiquetas, List<byte[]> recortes, byte[] sha) {
        this.nClases = nClases;
        this.etiquetas = etiquetas;
        this.recortes = recortes;
        this.sha = sha;
    }

    public static Cubs leer(Path archivo) throws IOException {
        return decodificar(Files.readAllBytes(archivo));
    }

    public static Cubs decodificar(byte[] datos) throws IOException {
        if (datos.length < CABECERA || !"CUBS".equals(new String(datos, 0, 4, StandardCharsets.US_ASCII))) {
            throw new IOException("no es un archivo CUBS");
        }
        ByteBuffer b = ByteBuffer.wrap(datos, 4, datos.length - 4);
        int version = b.getInt();
        int tipo = b.getInt();
        int alto = b.getInt();
        int ancho = b.getInt();
        int nClases = b.getInt();
        int n = b.getInt();
        if (version != 1) throw new IOException("versión de CUBS no soportada: " + version);
        if (tipo != TIPO_EMBEDDINGS) throw new IOException("tipoModelo " + tipo + ": se necesita 2 (embeddings)");
        if (alto != LADO || ancho != LADO) throw new IOException("muestras de " + alto + "x" + ancho + ": se necesita 64x64");
        if (n < 1 || (long) n * POR_MUESTRA != datos.length - (long) CABECERA) {
            throw new IOException("el tamaño no coincide con nMuestras = " + n);
        }
        int[] etiquetas = new int[n];
        List<byte[]> recortes = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            etiquetas[i] = b.getInt();
            if (etiquetas[i] < 0) throw new IOException("etiqueta negativa en la muestra " + i);
            byte[] r = new byte[LADO * LADO];
            b.get(r);
            recortes.add(r);
        }
        return new Cubs(nClases, etiquetas, recortes, Cable.sha256(datos));
    }

    public static byte[] codificar(int nClases, int[] etiquetas, List<byte[]> recortes) {
        if (etiquetas.length != recortes.size()) throw new IllegalArgumentException("etiquetas y recortes no coinciden");
        ByteBuffer b = ByteBuffer.allocate(CABECERA + etiquetas.length * POR_MUESTRA);
        b.put("CUBS".getBytes(StandardCharsets.US_ASCII));
        b.putInt(1).putInt(TIPO_EMBEDDINGS).putInt(LADO).putInt(LADO).putInt(nClases).putInt(etiquetas.length);
        for (int i = 0; i < etiquetas.length; i++) {
            if (recortes.get(i).length != LADO * LADO) throw new IllegalArgumentException("recorte mal medido");
            b.putInt(etiquetas[i]);
            b.put(recortes.get(i));
        }
        return b.array();
    }
}
