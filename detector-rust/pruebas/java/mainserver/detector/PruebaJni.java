package mainserver.detector;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Prueba del JNI desde Java: resultados calculables a mano, códigos de error, un handle por hilo y, si se indica
 * la carpeta, los casos golden.
 *
 * <p>Uso: {@code java -Xcheck:jni -cp <clases> mainserver.detector.PruebaJni <ruta de la biblioteca> [golden]}
 *
 * <p><b>Hilos:</b> la prueba de concurrencia crea 8, cada uno con su propio handle; solo comparten la lista de
 * fallos, protegida con {@code synchronized}.
 */
public final class PruebaJni {
  private static final int R = 4096;
  private static final List<String> fallos = new ArrayList<>();

  private static void exigir(boolean cumple, String que) {
    if (!cumple) {
      synchronized (fallos) {
        fallos.add(que);
      }
    }
  }

  /** Resultado de una llamada con búferes del tamaño justo. */
  private static final class Salida {
    final int n;
    final int[] cajas;
    final float[] puntuaciones;
    final byte[] recortes;

    Salida(long h, byte[] gris, int ancho, int alto, float umbral, int max) {
      cajas = new int[4 * max];
      puntuaciones = new float[max];
      recortes = new byte[R * max];
      n = DetectorNativo.detectar(h, gris, ancho, alto, umbral, cajas, puntuaciones, recortes);
    }

    boolean igual(Salida o) {
      return n == o.n
          && Arrays.equals(cajas, o.cajas)
          && Arrays.equals(puntuaciones, o.puntuaciones)
          && Arrays.equals(recortes, o.recortes);
    }
  }

  /** Ventana 8×8, p = sigmoide(20 · brillo medio − 10); caraMínPx 8, factor 4, nmsIoU 0,3. */
  private static byte[] modeloCuadrado() throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream s = new DataOutputStream(bytes); // big-endian
    s.writeBytes("CUBW");
    for (int v : new int[] {2, 1, 1, 8, 8, 0, 0, 1}) {
      s.writeInt(v);
    }
    s.writeFloat(8f);
    s.writeFloat(4f);
    s.writeFloat(0.3f);
    for (int v : new int[] {2, /* FLATTEN */ 2, /* LINEAR */ 0, 3, 64, 2}) {
      s.writeInt(v);
    }
    for (int i = 0; i < 64; i++) {
      s.writeFloat(0f);
      s.writeFloat(20f / 64f);
    }
    s.writeFloat(0f);
    s.writeFloat(-10f);
    return bytes.toByteArray();
  }

  private static byte[] frame(int ancho, int alto, int[]... esquinas) {
    byte[] gris = new byte[ancho * alto];
    for (int[] e : esquinas) {
      for (int y = e[1]; y < e[1] + 8; y++) {
        Arrays.fill(gris, y * ancho + e[0], y * ancho + e[0] + 8, (byte) 255);
      }
    }
    return gris;
  }

  private static void resultados(long h) {
    float p = (float) (1.0 / (1.0 + Math.exp(-10.0)));
    Salida una = new Salida(h, frame(32, 32, new int[] {8, 8}), 32, 32, 0.9f, 3);
    exigir(una.n == 1, "una cara: n = " + una.n);
    exigir(Arrays.equals(Arrays.copyOf(una.cajas, 4), new int[] {8, 8, 8, 8}), "caja de una cara");
    exigir(una.puntuaciones[0] == p, "puntuación " + una.puntuaciones[0]);
    exigir(una.recortes[0] == 0, "esquina del recorte");
    exigir((una.recortes[32 * 64 + 32] & 255) == 255, "centro del recorte");
    exigir((una.recortes[32 * 64 + 6] & 255) == 131, "píxel interpolado del recorte");
    exigir(una.cajas[4] == 0 && una.puntuaciones[1] == 0 && una.recortes[R] == 0, "no toca lo que sobra");

    byte[] dos = frame(32, 32, new int[] {20, 4}, new int[] {4, 20});
    Salida s = new Salida(h, dos, 32, 32, 0.9f, 3);
    exigir(s.n == 2, "dos caras: n = " + s.n);
    exigir(
        Arrays.equals(Arrays.copyOf(s.cajas, 8), new int[] {20, 4, 8, 8, 4, 20, 8, 8}),
        "orden de dos caras: " + Arrays.toString(s.cajas));
    exigir(
        Arrays.equals(Arrays.copyOfRange(s.recortes, 0, R), Arrays.copyOfRange(s.recortes, R, 2 * R)),
        "los dos recortes son iguales");
    exigir(new Salida(h, dos, 32, 32, 0.9f, 1).n == 1, "max = 1");
    exigir(new Salida(h, dos, 32, 32, 0.9f, 0).n == 0, "max = 0");
    // Un arreglo gris más largo de lo necesario es válido.
    exigir(new Salida(h, Arrays.copyOf(dos, 5000), 32, 32, 0.9f, 3).n == 2, "gris más largo");
  }

  private static void errores(long h) {
    byte[] g = new byte[32 * 32];
    int[] c = new int[8];
    float[] p = new float[2];
    byte[] r = new byte[2 * R];
    esperar(-2, DetectorNativo.detectar(0, g, 32, 32, 0.5f, c, p, r), "handle 0");
    esperar(-2, DetectorNativo.detectar(12345, g, 32, 32, 0.5f, c, p, r), "handle mal alineado");
    esperar(-1, DetectorNativo.detectar(h, null, 32, 32, 0.5f, c, p, r), "gris null");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 32, 0.5f, null, p, r), "cajas null");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 32, 0.5f, c, null, r), "puntuaciones null");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 32, 0.5f, c, p, null), "recortes null");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 33, 0.5f, c, p, r), "gris corto");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 32, 0.5f, new int[7], p, r), "cajas != 4·max");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 32, 0.5f, new int[9], p, r), "cajas != 4·max");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 32, 0.5f, c, p, new byte[R]), "recortes != 4096·max");
    esperar(-1, DetectorNativo.detectar(h, g, 0, 32, 0.5f, c, p, r), "ancho 0");
    esperar(-1, DetectorNativo.detectar(h, g, 32, -1, 0.5f, c, p, r), "alto negativo");
    esperar(-1, DetectorNativo.detectar(h, g, -32, -32, 0.5f, c, p, r), "lados negativos");
    esperar(-1, DetectorNativo.detectar(h, g, 65536, 65536, 0.5f, c, p, r), "producto que desborda");
    esperar(-1, DetectorNativo.detectar(h, new byte[1921], 1921, 1, 0.5f, c, p, r), "lado 1921");
    esperar(-1, DetectorNativo.detectar(h, g, 32, 32, Float.NaN, c, p, r), "umbral NaN");
    DetectorNativo.destruir(0);
  }

  private static void esperar(int codigo, int obtenido, String que) {
    exigir(codigo == obtenido, que + ": se esperaba " + codigo + " y llegó " + obtenido);
  }

  private static void concurrencia(byte[] modelo) throws InterruptedException {
    byte[] gris = frame(320, 240, new int[] {40, 40}, new int[] {200, 100}, new int[] {312, 232});
    long h = DetectorNativo.crear(modelo);
    Salida esperada = new Salida(h, gris, 320, 240, 0.9f, 8);
    DetectorNativo.destruir(h);
    exigir(esperada.n == 3, "tres caras: n = " + esperada.n);
    List<Thread> hilos = new ArrayList<>();
    for (int t = 0; t < 8; t++) {
      Thread hilo =
          new Thread(
              () -> {
                long propio = DetectorNativo.crear(modelo);
                for (int i = 0; i < 100; i++) {
                  exigir(new Salida(propio, gris, 320, 240, 0.9f, 8).igual(esperada), "otro resultado");
                  if (i % 25 == 0) {
                    System.gc();
                  }
                }
                DetectorNativo.destruir(propio);
              });
      hilos.add(hilo);
      hilo.start();
    }
    for (Thread hilo : hilos) {
      hilo.join();
    }
  }

  /** Casos de {@code ALGORITMO.md} §8, con las mismas tolerancias que la prueba de Rust. */
  private static int golden(File raiz) throws IOException {
    File[] casos = raiz.listFiles(File::isDirectory);
    if (casos == null) {
      return 0;
    }
    Arrays.sort(casos);
    for (File caso : casos) {
      long h = DetectorNativo.crear(Files.readAllBytes(new File(caso, "modelo.cubw").toPath()));
      exigir(h != 0, caso.getName() + ": no se pudo crear");
      try (DataInputStream f = abrir(new File(caso, "frame.gris"));
          DataInputStream e = abrir(new File(caso, "esperado.bin"))) {
        int ancho = f.readInt();
        int alto = f.readInt();
        byte[] gris = new byte[ancho * alto];
        f.readFully(gris);
        float umbral = e.readFloat();
        int max = e.readInt();
        int n = e.readInt();
        Salida s = new Salida(h, gris, ancho, alto, umbral, max);
        exigir(s.n == n, caso.getName() + ": n = " + s.n + ", se esperaba " + n);
        for (int i = 0; i < n; i++) {
          for (int k = 0; k < 4; k++) {
            int v = e.readInt();
            exigir(i >= s.n || Math.abs(v - s.cajas[4 * i + k]) <= 1, caso.getName() + ": caja " + i);
          }
          float p = e.readFloat();
          exigir(i >= s.n || Math.abs(p - s.puntuaciones[i]) <= 1e-4f, caso.getName() + ": puntuación " + i);
        }
        byte[] recortes = new byte[n * R];
        e.readFully(recortes);
        for (int i = 0; i < Math.min(n, s.n) * R; i++) {
          if (Math.abs((recortes[i] & 255) - (s.recortes[i] & 255)) > 1) {
            exigir(false, caso.getName() + ": recorte " + i / R);
            break;
          }
        }
      }
      DetectorNativo.destruir(h);
    }
    return casos.length;
  }

  private static DataInputStream abrir(File f) throws IOException {
    return new DataInputStream(Files.newInputStream(f.toPath()));
  }

  public static void main(String[] args) throws Exception {
    if (args.length < 1) {
      System.err.println("uso: PruebaJni <ruta de libdetector.so o detector.dll> [carpeta golden]");
      System.exit(2);
    }
    System.load(new File(args[0]).getAbsolutePath());

    byte[] modelo = modeloCuadrado();
    exigir(DetectorNativo.crear(null) == 0, "crear(null)");
    exigir(DetectorNativo.crear(new byte[0]) == 0, "crear(vacío)");
    exigir(DetectorNativo.crear(new byte[100]) == 0, "crear(basura)");
    exigir(DetectorNativo.crear(Arrays.copyOf(modelo, modelo.length - 1)) == 0, "crear(truncado)");
    long h = DetectorNativo.crear(modelo);
    exigir(h != 0, "crear(modelo válido)");
    if (h != 0) {
      resultados(h);
      errores(h);
      DetectorNativo.destruir(h);
      concurrencia(modelo);
    }
    int casos = args.length > 1 ? golden(new File(args[1])) : 0;

    if (fallos.isEmpty()) {
      System.out.println("prueba de JNI: bien (" + casos + " casos golden)");
    } else {
      fallos.stream().limit(20).forEach(x -> System.out.println("FALLA: " + x));
      System.out.println("prueba de JNI: CON " + fallos.size() + " FALLOS");
      System.exit(1);
    }
  }
}
