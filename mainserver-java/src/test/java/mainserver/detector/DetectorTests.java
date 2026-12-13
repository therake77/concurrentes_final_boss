package mainserver.detector;

import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import mainserver.T;
import mainserver.camaras.ImagenGris;

/**
 * Pruebas de {@link Detector} contra la biblioteca real (interfaces.md §6). La ruta de {@code libdetector.so} o
 * {@code detector.dll} llega por la variable de entorno {@code DETECTOR_LIB}; sin ella la suite se omite, para que
 * {@code build.sh test} pase en PCs sin Rust.
 *
 * <p>El modelo y los frames son los de {@code detector-rust/pruebas/java/.../PruebaJni.java}: resultados
 * calculables a mano.
 *
 * <p><b>Hilos:</b> la prueba de concurrencia crea 8, cada uno con su propio {@link Detector}; solo comparten un
 * contador atómico de diferencias.
 */
public final class DetectorTests {
  private DetectorTests() {}

  /** Ventana 8×8, p = sigmoide(20 · brillo medio − 10); caraMínPx 8, factor 4, nmsIoU 0,3. */
  static byte[] modeloCuadrado() throws IOException {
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

  /** Frame negro con cuadrados blancos de 8×8 en las esquinas dadas. */
  static ImagenGris frame(int ancho, int alto, int[]... esquinas) {
    byte[] gris = new byte[ancho * alto];
    for (int[] e : esquinas) {
      for (int y = e[1]; y < e[1] + 8; y++) {
        Arrays.fill(gris, y * ancho + e[0], y * ancho + e[0] + 8, (byte) 255);
      }
    }
    return new ImagenGris(ancho, alto, gris);
  }

  private static int codigo(Detector d, ImagenGris img, float umbral) {
    try {
      d.detectar(img, umbral);
      return 0;
    } catch (DetectorException e) {
      return e.codigo;
    }
  }

  public static void main(String[] args) throws Exception {
    System.out.println("DetectorTests");
    String lib = System.getenv("DETECTOR_LIB");
    if (lib == null || lib.isBlank()) {
      System.out.println("  omitida: falta DETECTOR_LIB (ruta de libdetector.so o detector.dll)");
      return;
    }
    DetectorNativo.cargar(lib);
    DetectorNativo.cargar(lib); // la segunda no hace nada
    byte[] modelo = modeloCuadrado();

    test("pesos inválidos se rechazan", () -> {
      for (byte[] malo : new byte[][] {new byte[0], new byte[100], Arrays.copyOf(modelo, modelo.length - 1)}) {
        boolean fallo = false;
        try (Detector d = new Detector(malo, 3)) {
          check(d != null, "");
        } catch (IllegalArgumentException e) {
          fallo = true;
        }
        check(fallo, "aceptó pesos inválidos de " + malo.length + " bytes");
      }
    });

    test("una cara: caja, puntuación y recorte", () -> {
      float p = (float) (1.0 / (1.0 + Math.exp(-10.0)));
      try (Detector d = new Detector(modelo, 3)) {
        List<Deteccion> r = d.detectar(frame(32, 32, new int[] {8, 8}), 0.9f);
        eq(1, r.size());
        Deteccion c = r.get(0);
        eq(List.of(8, 8, 8, 8), List.of(c.x(), c.y(), c.ancho(), c.alto()));
        check(c.puntuacion() == p, "puntuación " + c.puntuacion());
        eq(Deteccion.BYTES_RECORTE, c.recorte().length);
        eq(0, c.recorte()[0] & 255);
        eq(255, c.recorte()[32 * 64 + 32] & 255);
        eq(131, c.recorte()[32 * 64 + 6] & 255);
      }
    });

    test("dos caras: orden, maxCajas y búferes reutilizados", () -> {
      ImagenGris dos = frame(32, 32, new int[] {20, 4}, new int[] {4, 20});
      try (Detector d = new Detector(modelo, 3)) {
        List<Deteccion> r = d.detectar(dos, 0.9f);
        eq(2, r.size());
        eq(List.of(20, 4, 4, 20), List.of(r.get(0).x(), r.get(0).y(), r.get(1).x(), r.get(1).y()));
        eq(r.get(0).recorte(), r.get(1).recorte());
        // Otra llamada con el mismo detector no altera lo ya devuelto (son copias).
        byte[] antes = r.get(0).recorte().clone();
        eq(0, d.detectar(new ImagenGris(32, 32, new byte[32 * 32]), 0.9f).size());
        eq(antes, r.get(0).recorte());
      }
      try (Detector d = new Detector(modelo, 1)) {
        eq(1, d.detectar(dos, 0.9f).size());
      }
      try (Detector d = new Detector(modelo, 0)) {
        eq(0, d.detectar(dos, 0.9f).size());
      }
    });

    test("errores de la biblioteca se convierten en DetectorException", () -> {
      try (Detector d = new Detector(modelo, 2)) {
        eq(-1, codigo(d, new ImagenGris(1921, 1, new byte[1921]), 0.5f));
        eq(-1, codigo(d, new ImagenGris(1200, 1100, new byte[1200 * 1100]), 0.5f));
        eq(-1, codigo(d, frame(32, 32), Float.NaN));
        eq(0, codigo(d, new ImagenGris(1920, 1, new byte[1920]), 0.5f));
        try {
          d.detectar(new ImagenGris(1921, 1, new byte[1921]), 0.5f);
        } catch (DetectorException e) {
          check(e.getMessage().contains("1920x1080"), "mensaje sin el límite: " + e.getMessage());
        }
      }
    });

    test("cerrar es idempotente y bloquea el uso", () -> {
      Detector d = new Detector(modelo, 2);
      d.close();
      d.close();
      boolean fallo = false;
      try {
        d.detectar(frame(32, 32), 0.5f);
      } catch (IllegalStateException e) {
        fallo = true;
      }
      check(fallo, "usó un detector cerrado");
    });

    test("8 hilos con un detector cada uno dan el mismo resultado", () -> {
      ImagenGris img = frame(320, 240, new int[] {40, 40}, new int[] {200, 100}, new int[] {312, 232});
      List<Deteccion> esperado;
      try (Detector d = new Detector(modelo, 8)) {
        esperado = d.detectar(img, 0.9f);
      }
      eq(3, esperado.size());
      AtomicInteger distintos = new AtomicInteger();
      List<Thread> hilos = new ArrayList<>();
      for (int t = 0; t < 8; t++) {
        Thread hilo = new Thread(() -> {
          try (Detector propio = new Detector(modelo, 8)) {
            for (int i = 0; i < 100; i++) {
              if (!iguales(esperado, propio.detectar(img, 0.9f))) {
                distintos.incrementAndGet();
              }
            }
          } catch (DetectorException e) {
            distintos.incrementAndGet();
          }
        }, "prueba-detector-" + t);
        hilos.add(hilo);
        hilo.start();
      }
      for (Thread hilo : hilos) {
        hilo.join();
      }
      eq(0, distintos.get());
    });

    System.out.println("DetectorTests: " + T.passed + " ok, " + T.failed + " fallidas");
    System.exit(T.failed == 0 ? 0 : 1);
  }

  private static boolean iguales(List<Deteccion> a, List<Deteccion> b) {
    if (a.size() != b.size()) {
      return false;
    }
    for (int i = 0; i < a.size(); i++) {
      Deteccion x = a.get(i);
      Deteccion y = b.get(i);
      if (x.x() != y.x() || x.y() != y.y() || x.ancho() != y.ancho() || x.alto() != y.alto()
          || x.puntuacion() != y.puntuacion() || !Arrays.equals(x.recorte(), y.recorte())) {
        return false;
      }
    }
    return true;
  }
}
