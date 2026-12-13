package mainserver.camaras;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;

/**
 * Imagen en escala de grises, un byte por píxel, por filas. Es lo que recibe el detector (interfaces.md §5:
 * {@code const uint8_t* gris, ancho, alto}). El JPEG lo decodifica Java con {@code javax.imageio} (D-6).
 */
public record ImagenGris(int ancho, int alto, byte[] pixeles) {
  /** Límite de cordura: las cámaras van a 640×480 o menos (D-14). */
  public static final int MAX_LADO = 4096;

  public ImagenGris {
    if (ancho < 1 || alto < 1 || ancho > MAX_LADO || alto > MAX_LADO) {
      throw new IllegalArgumentException("tamaño de imagen fuera de rango: " + ancho + "x" + alto);
    }
    if (pixeles.length != ancho * alto) {
      throw new IllegalArgumentException("se esperaban " + (ancho * alto) + " píxeles");
    }
  }

  public int pixel(int x, int y) {
    return pixeles[y * ancho + x] & 0xFF;
  }

  /** Decodifica un JPEG y lo pasa a gris con luma BT.601 entera: (77·R + 150·G + 29·B + 128) >> 8. */
  public static ImagenGris decodificar(byte[] jpeg) throws IOException {
    BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
    if (img == null) {
      throw new IOException("no se pudo decodificar la imagen");
    }
    int w = img.getWidth();
    int h = img.getHeight();
    if (w > MAX_LADO || h > MAX_LADO) {
      throw new IOException("imagen demasiado grande: " + w + "x" + h);
    }
    byte[] gris = new byte[w * h];
    if (img.getType() == BufferedImage.TYPE_BYTE_GRAY
        && img.getRaster().getDataBuffer() instanceof DataBufferByte db
        && db.getData().length == gris.length) {
      System.arraycopy(db.getData(), 0, gris, 0, gris.length);
    } else {
      int[] fila = new int[w];
      for (int y = 0; y < h; y++) {
        img.getRGB(0, y, w, 1, fila, 0, w);
        int base = y * w;
        for (int x = 0; x < w; x++) {
          int p = fila[x];
          int r = (p >> 16) & 0xFF;
          int g = (p >> 8) & 0xFF;
          int b = p & 0xFF;
          gris[base + x] = (byte) ((77 * r + 150 * g + 29 * b + 128) >> 8);
        }
      }
    }
    return new ImagenGris(w, h, gris);
  }
}
