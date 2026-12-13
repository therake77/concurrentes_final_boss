package encuadre;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import mainserver.detector.Deteccion;

/** Pruebas de {@link Geometria}, del resumen y de la lógica de {@link PrepararEmbeddings}: no necesitan la biblioteca del detector. Un solo hilo. */
public final class PruebasEncuadre {
  private PruebasEncuadre() {}

  private static final List<String> fallos = new ArrayList<>();

  private static void exigir(boolean cumple, String que) {
    if (!cumple) {
      fallos.add(que);
    }
  }

  private static boolean cerca(double a, double b) {
    return Math.abs(a - b) < 1e-9;
  }

  public static void main(String[] args) throws IOException {
    // ALGORITMO.md §6: L = floor(1,2·max + 0,5); ox = floorDiv(2x + ancho − L, 2).
    Geometria.Cuadrado c = Geometria.cuadradoDetector(8, 8, 8, 8);
    exigir(c.equals(new Geometria.Cuadrado(7, 7, 10)), "caja 8×8 en (8, 8): " + c);
    c = Geometria.cuadradoDetector(0, 0, 10, 6);
    exigir(c.equals(new Geometria.Cuadrado(-1, -3, 12)), "caja pegada al borde: " + c);
    c = Geometria.cuadradoDetector(30, 40, 100, 100);
    exigir(c.equals(new Geometria.Cuadrado(20, 30, 120)), "caja 100×100: " + c);

    // Una caja de 107 da L = floor(128,4 + 0,5) = 128: mismo lado que CelebA.
    Geometria.Cuadrado igual = Geometria.cuadradoDetector(Geometria.CELEBA.x() + 11, Geometria.CELEBA.y() + 11,
        107, 107);
    exigir(igual.lado() == 128, "lado 128: " + igual);
    exigir(cerca(Geometria.iou(igual, igual), 1), "iou consigo mismo");
    exigir(cerca(Geometria.iou(Geometria.CELEBA, new Geometria.Cuadrado(500, 500, 10)), 0), "iou sin cruce");
    exigir(cerca(Geometria.iou(new Geometria.Cuadrado(0, 0, 10), new Geometria.Cuadrado(5, 0, 10)), 50.0 / 150),
        "iou medio cuadrado");

    // Reducción bilineal: imagen constante → constante; cuadrado fuera del frame → bordes replicados.
    byte[] gris = new byte[20 * 10];
    java.util.Arrays.fill(gris, (byte) 200);
    byte[] r = Geometria.recortar(gris, 20, 10, new Geometria.Cuadrado(-5, -5, 30), 64);
    boolean constante = true;
    for (byte b : r) {
      constante &= (b & 255) == 200;
    }
    exigir(constante, "recorte de imagen constante");
    // Reducción 2:1 de un tablero 0/255 por columnas: cada salida promedia una columna negra y una blanca.
    byte[] tablero = new byte[4 * 4];
    for (int i = 0; i < tablero.length; i++) {
      tablero[i] = (byte) ((i % 2) * 255);
    }
    byte[] mitad = Geometria.recortar(tablero, 4, 4, new Geometria.Cuadrado(0, 0, 4), 2);
    exigir((mitad[0] & 255) == 128, "promedio bilineal: " + (mitad[0] & 255));

    double[] v = {1, 2, 3, 4, 5};
    exigir(cerca(Geometria.percentil(v, 0.5), 3), "mediana");
    exigir(cerca(Geometria.percentil(v, 0.1), 1.4), "p10");
    exigir(Double.isNaN(Geometria.percentil(new double[0], 0.5)), "percentil vacío");

    List<double[]> m = new ArrayList<>();
    m.add(new double[] {1.2, 0.01, -0.02, 0.7});
    m.add(new double[] {1.4, 0.03, 0.00, 0.6});
    String s = MedirEncuadre.resumen(4, m, 1, 1, 0, 0.86f, "x.cubw");
    exigir(s.contains("medidas 2") && s.contains("sin cara 1 (25.0 %)"), "conteos del resumen:\n" + s);
    exigir(s.contains("1.3000"), "media de la escala:\n" + s);
    exigir(MedirEncuadre.mosaico(List.of(new byte[4096], new byte[4096])).getWidth() == 4 * 136 + 8,
        "ancho del mosaico");

    exigir(MedirEncuadre.esImagen(java.nio.file.Paths.get("000001.jpg")), "jpg");
    exigir(MedirEncuadre.esImagen(java.nio.file.Paths.get("182710.PNG")), "png");
    exigir(!MedirEncuadre.esImagen(java.nio.file.Paths.get("lista.txt")), "txt");

    pruebasPreparar();

    if (fallos.isEmpty()) {
      System.out.println("PruebasEncuadre: bien");
    } else {
      fallos.forEach(f -> System.out.println("FALLA: " + f));
      System.exit(1);
    }
  }

  private static Deteccion caja(int x, int y, int lado, float puntuacion) {
    return new Deteccion(x, y, lado, lado, puntuacion, new byte[Deteccion.BYTES_RECORTE]);
  }

  /** Lógica de {@link PrepararEmbeddings} que no necesita el detector. */
  private static void pruebasPreparar() throws IOException {
    // Cara alineada: la caja cuyo cuadrado de recorte (1,2 × caja) se parece al de CelebA (25, 50, 128).
    Deteccion cara = caja(36, 61, 107, 0.87f); // cuadrado (25, 50, 128): IoU 1
    Deteccion fondo = caja(0, 0, 30, 0.99f); // más puntuación, pero lejos de la cara
    exigir(PrepararEmbeddings.caraAlineada(List.of(fondo, cara)) == cara, "elige la cara alineada");
    exigir(PrepararEmbeddings.caraAlineada(List.of(fondo)) == null, "sin cara alineada");
    exigir(PrepararEmbeddings.caraAlineada(List.of()) == null, "sin cajas");
    exigir(PrepararEmbeddings.masGrande(List.of(fondo, cara)) == cara, "caja más grande");
    exigir(PrepararEmbeddings.masGrande(List.of()) == null, "más grande sin cajas");

    exigir(PrepararEmbeddings.sinExtension("000001.jpg").equals("000001"), "sin extensión");
    exigir(PrepararEmbeddings.sinExtension("sin").equals("sin"), "sin punto");

    // identity_CelebA.txt nombra .jpg; la réplica guarda .png: se une por el nombre sin extensión.
    Path dir = Files.createTempDirectory("preparar");
    try {
      Path fotos = Files.createDirectory(dir.resolve("fotos"));
      for (String n : List.of("000003.png", "000001.png", "000002.jpg", "000009.png")) {
        Files.write(fotos.resolve(n), new byte[0]);
      }
      Path ident = dir.resolve("identity_CelebA.txt");
      Files.writeString(ident, "000001.jpg 7\n000002.jpg 7\n000003.jpg 5\n000004.jpg 5\n\n");
      Map<Integer, List<String>> m = PrepararEmbeddings.leerIdentidades(ident, fotos);
      exigir(m.equals(Map.of(7, List.of("000001.png", "000002.jpg"), 5, List.of("000003.png"))),
          "identidades: " + m);
    } finally {
      try (Stream<Path> s = Files.walk(dir)) {
        for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(p);
        }
      }
    }

    // CUBS v1 (interfaces.md §7.5): cabecera big-endian y etiqueta + 4096 píxeles por muestra.
    PrepararEmbeddings.Resultado r = new PrepararEmbeddings.Resultado("a.png", "ok", cara);
    byte[] cubs = PrepararEmbeddings.cubs(1000, List.of(new PrepararEmbeddings.Muestra("entrenamiento", 3,
        "celeba:7", r), new PrepararEmbeddings.Muestra("entrenamiento", 999, "celeba:9", r)));
    ByteBuffer b = ByteBuffer.wrap(cubs);
    byte[] magia = new byte[4];
    b.get(magia);
    exigir(new String(magia, java.nio.charset.StandardCharsets.US_ASCII).equals("CUBS"), "magia CUBS");
    int[] cabecera = {b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt(), b.getInt()};
    exigir(Arrays.equals(cabecera, new int[] {1, 2, 64, 64, 1000, 2}), "cabecera CUBS " + Arrays.toString(cabecera));
    exigir(cubs.length == 28 + 2 * 4100 && b.getInt() == 3 && b.getInt(28 + 4100) == 999, "muestras CUBS");

    PrepararEmbeddings.Cupo c = PrepararEmbeddings.Cupo.leer("1000x20", "entrenamiento");
    exigir(c.identidades() == 1000 && c.fotos() == 20, "cupo");
  }
}
