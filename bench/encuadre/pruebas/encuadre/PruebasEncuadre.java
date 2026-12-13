package encuadre;

import java.util.ArrayList;
import java.util.List;

/** Pruebas de {@link Geometria} y del resumen: no necesitan la biblioteca del detector. Un solo hilo. */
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

  public static void main(String[] args) {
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

    if (fallos.isEmpty()) {
      System.out.println("PruebasEncuadre: bien");
    } else {
      fallos.forEach(f -> System.out.println("FALLA: " + f));
      System.exit(1);
    }
  }
}
