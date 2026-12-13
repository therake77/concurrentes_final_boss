package detector.golden;

import detector.referencia.Caja;
import detector.referencia.DetectorReferencia;
import detector.referencia.Gris;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Un caso golden (ALGORITMO.md §8): carpeta con {@code modelo.cubw}, {@code frame.gris} y
 * {@code esperado.bin}, todo big-endian.
 */
public final class CasoGolden {
  public byte[] modelo;
  public Gris frame;
  public float umbral;
  public int maxCajas;
  public final List<Caja> cajas = new ArrayList<>();
  public final List<byte[]> recortes = new ArrayList<>();

  public void escribir(Path carpeta) throws IOException {
    Files.createDirectories(carpeta);
    Files.write(carpeta.resolve("modelo.cubw"), modelo);
    try (DataOutputStream o = new DataOutputStream(Files.newOutputStream(carpeta.resolve("frame.gris")))) {
      o.writeInt(frame.ancho);
      o.writeInt(frame.alto);
      o.write(frame.pixeles);
    }
    try (DataOutputStream o = new DataOutputStream(Files.newOutputStream(carpeta.resolve("esperado.bin")))) {
      o.writeFloat(umbral);
      o.writeInt(maxCajas);
      o.writeInt(cajas.size());
      for (Caja c : cajas) {
        o.writeInt(c.x);
        o.writeInt(c.y);
        o.writeInt(c.ancho);
        o.writeInt(c.alto);
        o.writeFloat(c.puntuacion);
      }
      for (byte[] r : recortes) {
        o.write(r);
      }
    }
  }

  public static CasoGolden leer(Path carpeta) throws IOException {
    CasoGolden g = new CasoGolden();
    g.modelo = Files.readAllBytes(carpeta.resolve("modelo.cubw"));
    ByteBuffer f = ByteBuffer.wrap(Files.readAllBytes(carpeta.resolve("frame.gris")));
    int ancho = f.getInt();
    int alto = f.getInt();
    byte[] pixeles = new byte[ancho * alto];
    f.get(pixeles);
    if (f.hasRemaining()) {
      throw new IOException("frame.gris con bytes sobrantes");
    }
    g.frame = new Gris(ancho, alto, pixeles);
    try (DataInputStream in = new DataInputStream(Files.newInputStream(carpeta.resolve("esperado.bin")))) {
      g.umbral = in.readFloat();
      g.maxCajas = in.readInt();
      int n = in.readInt();
      for (int i = 0; i < n; i++) {
        int x = in.readInt();
        int y = in.readInt();
        int w = in.readInt();
        int h = in.readInt();
        g.cajas.add(new Caja(x, y, w, h, in.readFloat(), 0, 0, 0, 0));
      }
      for (int i = 0; i < n; i++) {
        byte[] r = new byte[4096];
        in.readFully(r);
        g.recortes.add(r);
      }
      if (in.read() >= 0) {
        throw new IOException("esperado.bin con bytes sobrantes");
      }
    }
    return g;
  }

  /** Calcula las cajas y recortes esperados con la referencia. */
  public void calcular() {
    DetectorReferencia d = DetectorReferencia.cargar(modelo);
    cajas.clear();
    recortes.clear();
    for (Caja c : d.detectar(frame, umbral, maxCajas)) {
      cajas.add(c);
      recortes.add(DetectorReferencia.recorte(frame, c));
    }
  }

  /** Compara el caso guardado contra la referencia actual con las tolerancias de §8; "" si coincide. */
  public String comprobar() {
    DetectorReferencia d = DetectorReferencia.cargar(modelo);
    List<Caja> r = d.detectar(frame, umbral, maxCajas);
    if (r.size() != cajas.size()) {
      return "n esperado " + cajas.size() + ", obtenido " + r.size();
    }
    for (int i = 0; i < r.size(); i++) {
      Caja a = cajas.get(i);
      Caja b = r.get(i);
      if (Math.abs(a.x - b.x) > 1 || Math.abs(a.y - b.y) > 1 || Math.abs(a.ancho - b.ancho) > 1
          || Math.abs(a.alto - b.alto) > 1 || Math.abs(a.puntuacion - b.puntuacion) > 1e-4) {
        return "caja " + i + ": esperada " + a + ", obtenida " + b;
      }
      byte[] recorte = DetectorReferencia.recorte(frame, b);
      for (int k = 0; k < 4096; k++) {
        if (Math.abs((recorte[k] & 0xFF) - (recortes.get(i)[k] & 0xFF)) > 1) {
          return "recorte " + i + " difiere en el píxel " + k;
        }
      }
    }
    return "";
  }
}
