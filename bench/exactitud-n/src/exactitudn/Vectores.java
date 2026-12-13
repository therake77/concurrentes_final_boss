package exactitudn;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Embeddings de un dataset con un modelo, y su caché en disco. El formato es local de esta herramienta
 * (no es una interfaz del sistema): {@code "CVEC"}, int32 version = 1, SHA-256 del CUBS, SHA-256 del
 * modelo, int32 n, int32 dimensión y por muestra int32 etiqueta + dimensión x float32. Big-endian.
 */
public record Vectores(byte[] shaDataset, byte[] shaModelo, int[] etiquetas, float[][] v) {

    public void guardar(Path archivo) throws IOException {
        int dim = v[0].length;
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 32 + 32 + 8 + etiquetas.length * (4 + 4 * dim));
        b.put("CVEC".getBytes(StandardCharsets.US_ASCII)).putInt(1).put(shaDataset).put(shaModelo);
        b.putInt(etiquetas.length).putInt(dim);
        for (int i = 0; i < etiquetas.length; i++) {
            b.putInt(etiquetas[i]);
            for (float x : v[i]) b.putFloat(x);
        }
        Path padre = archivo.toAbsolutePath().getParent();
        Files.createDirectories(padre);
        // Se escribe aparte y se renombra: un corte no deja un caché a medias.
        Path parcial = padre.resolve(archivo.getFileName() + ".parcial");
        Files.write(parcial, b.array());
        try {
            Files.move(parcial, archivo, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(parcial, archivo, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static Vectores leer(Path archivo) throws IOException {
        byte[] datos = Files.readAllBytes(archivo);
        if (datos.length < 80 || !"CVEC".equals(new String(datos, 0, 4, StandardCharsets.US_ASCII))) {
            throw new IOException("no es un caché de vectores: " + archivo);
        }
        ByteBuffer b = ByteBuffer.wrap(datos, 4, datos.length - 4);
        if (b.getInt() != 1) throw new IOException("versión de caché no soportada: " + archivo);
        byte[] dataset = new byte[32];
        byte[] modelo = new byte[32];
        b.get(dataset).get(modelo);
        int n = b.getInt();
        int dim = b.getInt();
        if (n < 1 || dim < 1 || dim > 4096 || (long) n * (4 + 4L * dim) != b.remaining()) {
            throw new IOException("caché truncado o dañado: " + archivo);
        }
        int[] etiquetas = new int[n];
        float[][] v = new float[n][dim];
        for (int i = 0; i < n; i++) {
            etiquetas[i] = b.getInt();
            for (int j = 0; j < dim; j++) v[i][j] = b.getFloat();
        }
        return new Vectores(dataset, modelo, etiquetas, v);
    }
}
