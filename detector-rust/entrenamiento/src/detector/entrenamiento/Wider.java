package detector.entrenamiento;

import detector.referencia.Caja;
import detector.referencia.Imagenes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Anotaciones de WIDER FACE ({@code wider_face_train_bbx_gt.txt}) y listas de imágenes. */
public final class Wider {
  /** Una cara anotada: x, y, ancho, alto, desenfoque, expresión, iluminación, inválida, oclusión, pose. */
  public static final class Cara {
    public final int x;
    public final int y;
    public final int ancho;
    public final int alto;
    public final int desenfoque;
    public final int invalida;
    public final int oclusion;

    public Cara(int x, int y, int ancho, int alto, int desenfoque, int invalida, int oclusion) {
      this.x = x;
      this.y = y;
      this.ancho = ancho;
      this.alto = alto;
      this.desenfoque = desenfoque;
      this.invalida = invalida;
      this.oclusion = oclusion;
    }

    /** D-33: al menos 24 px de alto, sin desenfoque fuerte, oclusión fuerte ni marca de inválida. */
    public boolean esPositiva() {
      return alto >= 24 && ancho > 0 && desenfoque != 2 && oclusion != 2 && invalida == 0;
    }

    public Caja caja() {
      return new Caja(x, y, ancho, alto);
    }

    /** El cuadrado de 1,2 veces que el detector debería devolver (ALGORITMO.md §6). */
    public Caja cuadrado() {
      int lado = Imagenes.ladoRecorte(ancho, alto);
      return new Caja(Math.floorDiv(2 * x + ancho - lado, 2), Math.floorDiv(2 * y + alto - lado, 2), lado, lado);
    }
  }

  private Wider() {
  }

  public static Map<String, List<Cara>> anotaciones(Path archivo) throws IOException {
    List<String> lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
    Map<String, List<Cara>> r = new LinkedHashMap<>();
    int i = 0;
    while (i < lineas.size()) {
      String nombre = lineas.get(i).trim();
      if (nombre.isEmpty()) {
        i++;
        continue;
      }
      validarNombre(nombre);
      int n = Integer.parseInt(lineas.get(i + 1).trim());
      List<Cara> caras = new ArrayList<>();
      for (int k = 0; k < n; k++) {
        String[] v = lineas.get(i + 2 + k).trim().split("\\s+");
        caras.add(new Cara(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]),
            Integer.parseInt(v[3]), Integer.parseInt(v[4]), Integer.parseInt(v[7]), Integer.parseInt(v[8])));
      }
      r.put(nombre, caras);
      i += 2 + Math.max(n, 1); // con 0 caras hay igualmente una línea de ceros
    }
    return r;
  }

  /** Los nombres vienen de un archivo descargado: no pueden salirse de la carpeta de imágenes. */
  private static void validarNombre(String nombre) throws IOException {
    if (!nombre.endsWith(".jpg") || nombre.startsWith("/") || nombre.contains("..") || nombre.contains("\\")
        || nombre.contains(":")) {
      throw new IOException("nombre de imagen inesperado: " + nombre);
    }
  }

  /** Lista de cadenas {@code "parte": [ ... ]} de un JSON como el de la partición del dataset. */
  public static List<String> particion(Path json, String parte) throws IOException {
    String texto = Files.readString(json, StandardCharsets.UTF_8);
    Matcher inicio = Pattern.compile("\"" + Pattern.quote(parte) + "\"\\s*:\\s*\\[").matcher(texto);
    if (!inicio.find()) {
      throw new IOException(json + " no tiene la lista \"" + parte + "\"");
    }
    List<String> r = new ArrayList<>();
    Matcher cadena = Pattern.compile("\\s*,?\\s*(?:\"([^\"\\\\]*)\"|(\\]))").matcher(texto);
    int posicion = inicio.end();
    while (cadena.find(posicion) && cadena.start() == posicion && cadena.group(1) != null) {
      validarNombre(cadena.group(1));
      r.add(cadena.group(1));
      posicion = cadena.end();
    }
    return r;
  }

  /**
   * Imágenes elegidas por las opciones comunes: {@code --particion j.json --parte nombre}, o
   * {@code --particion j.json --excluir nombre}, o todas las anotadas. Salen barajadas con la semilla.
   */
  public static List<String> elegir(Opciones o, Map<String, List<Cara>> anotaciones, long semilla)
      throws IOException {
    String json = o.texto("particion", "");
    String parte = o.texto("parte", "");
    String excluir = o.texto("excluir", "");
    List<String> r;
    if (json.isEmpty()) {
      r = new ArrayList<>(anotaciones.keySet());
    } else if (!parte.isEmpty()) {
      r = particion(java.nio.file.Paths.get(json), parte);
    } else if (!excluir.isEmpty()) {
      r = new ArrayList<>(anotaciones.keySet());
      r.removeAll(new java.util.HashSet<>(particion(java.nio.file.Paths.get(json), excluir)));
    } else {
      throw new IllegalArgumentException("con --particion hace falta --parte o --excluir");
    }
    Collections.sort(r);
    Collections.shuffle(r, new Random(semilla));
    return r;
  }
}
