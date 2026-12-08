package detector.referencia;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;

/** Imagen en gris, un byte por píxel, por filas de arriba abajo. */
public final class Gris {
  public final int ancho;
  public final int alto;
  public final byte[] pixeles;

  public Gris(int ancho, int alto, byte[] pixeles) {
    if (ancho < 1 || alto < 1 || pixeles.length != (long) ancho * alto) {
      throw new IllegalArgumentException("imagen incoherente: " + ancho + "x" + alto);
    }
    this.ancho = ancho;
    this.alto = alto;
    this.pixeles = pixeles;
  }

  public Gris(int ancho, int alto) {
    this(ancho, alto, new byte[ancho * alto]);
  }

  public int pixel(int x, int y) {
    return pixeles[y * ancho + x] & 0xFF;
  }

  public void poner(int x, int y, int valor) {
    pixeles[y * ancho + x] = (byte) Math.max(0, Math.min(255, valor));
  }

  /** Lee un archivo de imagen y lo pasa a gris con la luma de {@code MainServer} (ALGORITMO.md §10). */
  public static Gris leer(File archivo) throws IOException {
    BufferedImage img = ImageIO.read(archivo);
    if (img == null) {
      throw new IOException("no se pudo decodificar " + archivo);
    }
    return desde(img);
  }

  public static Gris desde(BufferedImage img) {
    int w = img.getWidth();
    int h = img.getHeight();
    byte[] gris = new byte[w * h];
    if (img.getType() == BufferedImage.TYPE_BYTE_GRAY
        && img.getRaster().getDataBuffer() instanceof DataBufferByte
        && ((DataBufferByte) img.getRaster().getDataBuffer()).getData().length == gris.length) {
      System.arraycopy(((DataBufferByte) img.getRaster().getDataBuffer()).getData(), 0, gris, 0, gris.length);
    } else {
      int[] fila = new int[w];
      for (int y = 0; y < h; y++) {
        img.getRGB(0, y, w, 1, fila, 0, w);
        for (int x = 0; x < w; x++) {
          int p = fila[x];
          int r = (p >> 16) & 0xFF;
          int g = (p >> 8) & 0xFF;
          int b = p & 0xFF;
          gris[y * w + x] = (byte) ((77 * r + 150 * g + 29 * b + 128) >> 8);
        }
      }
    }
    return new Gris(w, h, gris);
  }
}
