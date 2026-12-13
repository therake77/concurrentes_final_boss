package encuadre;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import mainserver.camaras.ImagenGris;
import mainserver.detector.Deteccion;
import mainserver.detector.Detector;
import mainserver.detector.DetectorException;
import mainserver.detector.DetectorNativo;

/**
 * Mide cuánto difiere el encuadre del recorte de 64×64 que entrega el detector (el que recibe la red de embeddings
 * en producción) del recorte de CelebA con que se entrena esa red (D-33).
 *
 * <p>Para cada imagen alineada de CelebA (JPEG o PNG) corre el detector de producción ({@code mainserver.detector.Detector}, con
 * la misma conversión a gris que {@code MainServer}), toma la caja de mayor puntuación y compara el cuadrado que
 * lee el detector para el recorte con el cuadrado de 128×128 de D-33:
 *
 * <ul>
 *   <li>{@code escala = L / 128}: mayor que 1 si el recorte del detector abarca más (la cara se ve más chica).
 *   <li>{@code dx}, {@code dy}: desplazamiento del centro del detector respecto al de CelebA, en fracciones de 128
 *       (positivo = a la derecha o hacia abajo).
 *   <li>{@code iou}: superposición de los dos cuadrados.
 * </ul>
 *
 * <p>Salidas en {@code --salida}: {@code encuadre.csv} (una fila por imagen), {@code resumen.txt} y
 * {@code muestras.png} (pares recorte del detector | recorte de CelebA). La herramienta no decide nada: el equipo
 * elige con el resultado.
 *
 * <p>Uso: {@code java --enable-native-access=ALL-UNNAMED -cp build encuadre.MedirEncuadre --lib <libdetector>
 * --modelo <detector.cubw> --celeba <img_align_celeba> [--n 2000] [--umbral 0,86] [--max-cajas 4]
 * [--salida data/encuadre]}
 *
 * <p><b>Hilos:</b> uno solo (el principal), con un único {@link Detector}; no hay estado compartido ni candados.
 * Los hilos internos de la biblioteca se fijan con {@code DETECTOR_HILOS}.
 */
public final class MedirEncuadre {
  private MedirEncuadre() {}

  private static final int MUESTRAS = 32;

  public static void main(String[] args) throws Exception {
    Map<String, String> o = opciones(args);
    String lib = o.get("lib");
    String modelo = o.get("modelo");
    String celeba = o.get("celeba");
    if (lib == null || modelo == null || celeba == null) {
      uso("faltan --lib, --modelo o --celeba");
    }
    int n = Integer.parseInt(o.getOrDefault("n", "2000"));
    float umbral = Float.parseFloat(o.getOrDefault("umbral", "0.86").replace(',', '.'));
    int maxCajas = Integer.parseInt(o.getOrDefault("max-cajas", "4"));
    Path salida = Paths.get(o.getOrDefault("salida", "data/encuadre"));
    if (n < 1 || maxCajas < 1) {
      uso("--n y --max-cajas deben ser al menos 1");
    }

    List<Path> imagenes;
    try (Stream<Path> s = Files.list(Paths.get(celeba))) {
      imagenes = s.filter(MedirEncuadre::esImagen)
          .sorted()
          .limit(n)
          .toList();
    }
    if (imagenes.isEmpty()) {
      uso("no hay imágenes .jpg ni .png en " + celeba);
    }
    Files.createDirectories(salida);
    DetectorNativo.cargar(lib);

    List<double[]> metricas = new ArrayList<>(); // escala, dx, dy, iou
    int sinCara = 0;
    int otroTamano = 0;
    int errores = 0;
    List<byte[]> pares = new ArrayList<>();
    try (Detector detector = new Detector(Files.readAllBytes(Paths.get(modelo)), maxCajas);
        BufferedWriter csv = Files.newBufferedWriter(salida.resolve("encuadre.csv"), StandardCharsets.UTF_8)) {
      csv.write("imagen,estado,x,y,ancho,alto,puntuacion,lado,ox,oy,escala,dx,dy,iou\n");
      for (Path p : imagenes) {
        String nombre = p.getFileName().toString();
        ImagenGris img;
        try {
          img = ImagenGris.decodificar(Files.readAllBytes(p));
        } catch (IOException e) {
          errores++;
          csv.write(nombre + ",ilegible,,,,,,,,,,,,\n");
          continue;
        }
        if (img.ancho() != Geometria.CELEBA_ANCHO || img.alto() != Geometria.CELEBA_ALTO) {
          // El recorte de D-33 solo tiene sentido en la imagen alineada de 178×218.
          otroTamano++;
          csv.write(nombre + ",otro-tamano,,,,,,,,,,,,\n");
          continue;
        }
        List<Deteccion> cajas;
        try {
          cajas = detector.detectar(img, umbral);
        } catch (DetectorException e) {
          errores++;
          csv.write(nombre + ",error " + e.codigo + ",,,,,,,,,,,,\n");
          continue;
        }
        if (cajas.isEmpty()) {
          sinCara++;
          csv.write(nombre + ",sin-cara,,,,,,,,,,,,\n");
          continue;
        }
        Deteccion d = cajas.get(0); // la de mayor puntuación
        Geometria.Cuadrado det = Geometria.cuadradoDetector(d.x(), d.y(), d.ancho(), d.alto());
        Geometria.Cuadrado cel = Geometria.CELEBA;
        double escala = det.lado() / (double) cel.lado();
        double dx = (det.centroX() - cel.centroX()) / cel.lado();
        double dy = (det.centroY() - cel.centroY()) / cel.lado();
        double iou = Geometria.iou(det, cel);
        metricas.add(new double[] {escala, dx, dy, iou});
        csv.write(String.format(Locale.ROOT, "%s,ok,%d,%d,%d,%d,%.5f,%d,%d,%d,%.4f,%.4f,%.4f,%.4f%n", nombre, d.x(),
            d.y(), d.ancho(), d.alto(), d.puntuacion(), det.lado(), det.x(), det.y(), escala, dx, dy, iou));
        if (pares.size() < 2 * MUESTRAS) {
          pares.add(d.recorte());
          pares.add(Geometria.recortar(img.pixeles(), img.ancho(), img.alto(), cel, Deteccion.LADO_RECORTE));
        }
      }
    }

    String resumen = resumen(imagenes.size(), metricas, sinCara, otroTamano, errores, umbral, modelo);
    Files.writeString(salida.resolve("resumen.txt"), resumen, StandardCharsets.UTF_8);
    System.out.print(resumen);
    if (!pares.isEmpty()) {
      ImageIO.write(mosaico(pares), "png", salida.resolve("muestras.png").toFile());
    }
    System.out.println("salidas en " + salida.toAbsolutePath());
  }

  /**
   * CelebA original trae JPEG; algunas réplicas (p. ej. la de Hugging Face) guardan las mismas imágenes en PNG.
   * {@code ImagenGris.decodificar} usa {@code javax.imageio} y lee los dos.
   */
  static boolean esImagen(Path p) {
    String nombre = p.getFileName().toString().toLowerCase(Locale.ROOT);
    return nombre.endsWith(".jpg") || nombre.endsWith(".jpeg") || nombre.endsWith(".png");
  }

  static String resumen(int total, List<double[]> metricas, int sinCara, int otroTamano, int errores, float umbral,
      String modelo) {
    StringBuilder s = new StringBuilder();
    s.append("Encuadre: recorte del detector frente al recorte de CelebA (D-33)\n");
    s.append(String.format(Locale.ROOT, "modelo %s, umbral %.3f%n", modelo, umbral));
    s.append(String.format(Locale.ROOT, "imágenes %d: medidas %d, sin cara %d (%.1f %%), otro tamaño %d, errores %d%n",
        total, metricas.size(), sinCara, 100.0 * sinCara / total, otroTamano, errores));
    if (metricas.isEmpty()) {
      s.append("sin medidas\n");
      return s.toString();
    }
    String[] nombres = {"escala (L/128)", "dx (/128)", "dy (/128)", "iou"};
    s.append(String.format(Locale.ROOT, "%-16s %9s %9s %9s %9s%n", "métrica", "media", "p10", "mediana", "p90"));
    for (int k = 0; k < nombres.length; k++) {
      final int col = k;
      double[] v = metricas.stream().mapToDouble(m -> m[col]).sorted().toArray();
      double media = Arrays.stream(v).average().orElse(Double.NaN);
      s.append(String.format(Locale.ROOT, "%-16s %9.4f %9.4f %9.4f %9.4f%n", nombres[k], media,
          Geometria.percentil(v, 0.1), Geometria.percentil(v, 0.5), Geometria.percentil(v, 0.9)));
    }
    s.append("Lectura: escala ≈ 1 y dx, dy ≈ 0 → mismo encuadre. escala > 1 → el detector entrega la cara más chica\n");
    s.append("que en el entrenamiento de embeddings; escala < 1 → más grande.\n");
    return s.toString();
  }

  /** Pares (detector | CelebA) en 4 columnas, con 8 px de separación, en gris. */
  static BufferedImage mosaico(List<byte[]> pares) {
    int lado = Deteccion.LADO_RECORTE;
    int sep = 8;
    int columnas = 4;
    int n = pares.size() / 2;
    int filas = (n + columnas - 1) / columnas;
    int ancho = columnas * (2 * lado + sep) + sep;
    int alto = filas * (lado + sep) + sep;
    BufferedImage img = new BufferedImage(ancho, alto, BufferedImage.TYPE_BYTE_GRAY);
    byte[] destino = ((DataBufferByte) img.getRaster().getDataBuffer()).getData();
    Arrays.fill(destino, (byte) 128);
    for (int i = 0; i < n; i++) {
      int x0 = sep + (i % columnas) * (2 * lado + sep);
      int y0 = sep + (i / columnas) * (lado + sep);
      for (int k = 0; k < 2; k++) {
        byte[] r = pares.get(2 * i + k);
        for (int y = 0; y < lado; y++) {
          System.arraycopy(r, y * lado, destino, (y0 + y) * ancho + x0 + k * lado, lado);
        }
      }
    }
    return img;
  }

  private static Map<String, String> opciones(String[] args) {
    Map<String, String> o = new HashMap<>();
    for (int i = 0; i < args.length; i++) {
      if (!args[i].startsWith("--") || i + 1 >= args.length) {
        uso("argumento inválido: " + args[i]);
      }
      o.put(args[i].substring(2), args[++i]);
    }
    return o;
  }

  private static void uso(String motivo) {
    System.err.println(motivo);
    System.err.println("uso: MedirEncuadre --lib <libdetector> --modelo <detector.cubw> --celeba <img_align_celeba>"
        + " [--n 2000] [--umbral 0,86] [--max-cajas 4] [--salida data/encuadre]");
    System.exit(2);
  }
}
