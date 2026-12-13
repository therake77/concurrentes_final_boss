package detector.entrenamiento;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Muestras de entrenamiento CUBS v1 (interfaces.md §7.5) del detector: tipoModelo 1, 2 clases (1 = cara),
 * píxeles en gris por filas.
 */
public final class Cubs {
  private static final int MAGIA = 0x43554253; // "CUBS"

  public final int alto;
  public final int ancho;
  public final int n;
  public final int[] etiquetas;
  private final byte[][] muestras;

  private Cubs(int alto, int ancho, int[] etiquetas, byte[][] muestras) {
    this.alto = alto;
    this.ancho = ancho;
    this.n = etiquetas.length;
    this.etiquetas = etiquetas;
    this.muestras = muestras;
  }

  public static Cubs de(int alto, int ancho, List<byte[]> muestras, List<Integer> etiquetas) {
    if (muestras.size() != etiquetas.size()) {
      throw new IllegalArgumentException("muestras y etiquetas no coinciden");
    }
    int[] e = new int[etiquetas.size()];
    for (int i = 0; i < e.length; i++) {
      e[i] = etiquetas.get(i);
      if ((e[i] != 0 && e[i] != 1) || muestras.get(i).length != alto * ancho) {
        throw new IllegalArgumentException("muestra " + i + " inválida");
      }
    }
    return new Cubs(alto, ancho, e, muestras.toArray(new byte[0][]));
  }

  public byte[] muestra(int i) {
    return muestras[i];
  }

  public int positivos() {
    int p = 0;
    for (int e : etiquetas) {
      p += e;
    }
    return p;
  }

  public static Cubs leer(Path archivo) throws IOException {
    long largo = Files.size(archivo);
    try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(archivo), 1 << 20))) {
      if (largo < 28 || in.readInt() != MAGIA) {
        throw new IOException(archivo + ": no es CUBS");
      }
      int version = in.readInt();
      int tipo = in.readInt();
      int alto = in.readInt();
      int ancho = in.readInt();
      int clases = in.readInt();
      int n = in.readInt();
      if (version != 1 || tipo != 1 || clases != 2 || alto < 8 || alto > 128 || ancho < 8 || ancho > 128) {
        throw new IOException(archivo + ": no es un CUBS v1 de detector (versión " + version + ", tipo " + tipo
            + ", " + alto + "x" + ancho + ", " + clases + " clases)");
      }
      if (n < 0 || largo != 28 + (long) n * (4 + alto * ancho)) {
        throw new IOException(archivo + ": el tamaño no corresponde a " + n + " muestras");
      }
      int[] etiquetas = new int[n];
      byte[][] muestras = new byte[n][alto * ancho];
      for (int i = 0; i < n; i++) {
        etiquetas[i] = in.readInt();
        if (etiquetas[i] != 0 && etiquetas[i] != 1) {
          throw new IOException(archivo + ": etiqueta " + etiquetas[i] + " en la muestra " + i);
        }
        in.readFully(muestras[i]);
      }
      return new Cubs(alto, ancho, etiquetas, muestras);
    }
  }

  /** Junta varios conjuntos del mismo tamaño de muestra. */
  public static Cubs juntar(List<Cubs> partes) {
    List<byte[]> m = new ArrayList<>();
    List<Integer> e = new ArrayList<>();
    for (Cubs c : partes) {
      if (c.alto != partes.get(0).alto || c.ancho != partes.get(0).ancho) {
        throw new IllegalArgumentException("conjuntos de distinto tamaño de muestra");
      }
      for (int i = 0; i < c.n; i++) {
        m.add(c.muestras[i]);
        e.add(c.etiquetas[i]);
      }
    }
    return de(partes.get(0).alto, partes.get(0).ancho, m, e);
  }

  /** Escribe a un temporal y renombra, para no dejar archivos a medias. */
  public void escribir(Path archivo) throws IOException {
    Path temporal = archivo.resolveSibling(archivo.getFileName() + ".tmp");
    try (DataOutputStream out = new DataOutputStream(
        new BufferedOutputStream(Files.newOutputStream(temporal), 1 << 20))) {
      out.writeInt(MAGIA);
      out.writeInt(1);
      out.writeInt(1);
      out.writeInt(alto);
      out.writeInt(ancho);
      out.writeInt(2);
      out.writeInt(n);
      for (int i = 0; i < n; i++) {
        out.writeInt(etiquetas[i]);
        out.write(muestras[i]);
      }
    }
    Files.move(temporal, archivo, StandardCopyOption.REPLACE_EXISTING);
  }
}
