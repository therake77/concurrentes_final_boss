package detector.entrenamiento;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Argumentos {@code --nombre valor} (o {@code --bandera}); avisa de los que sobran. */
public final class Opciones {
  private final Map<String, String> valores = new LinkedHashMap<>();
  private final Set<String> usadas = new LinkedHashSet<>();

  public Opciones(String[] args) {
    for (int i = 0; i < args.length; i++) {
      if (!args[i].startsWith("--")) {
        throw new IllegalArgumentException("argumento inesperado: " + args[i]);
      }
      String nombre = args[i].substring(2);
      if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
        valores.put(nombre, args[++i]);
      } else {
        valores.put(nombre, "");
      }
    }
  }

  public boolean tiene(String nombre) {
    usadas.add(nombre);
    return valores.containsKey(nombre);
  }

  public String texto(String nombre, String porDefecto) {
    usadas.add(nombre);
    return valores.getOrDefault(nombre, porDefecto);
  }

  public String obligatorio(String nombre) {
    String v = texto(nombre, null);
    if (v == null || v.isEmpty()) {
      throw new IllegalArgumentException("falta --" + nombre);
    }
    return v;
  }

  public Path ruta(String nombre) {
    return Paths.get(obligatorio(nombre));
  }

  public int entero(String nombre, int porDefecto) {
    String v = texto(nombre, null);
    return v == null ? porDefecto : Integer.parseInt(v);
  }

  public double decimal(String nombre, double porDefecto) {
    String v = texto(nombre, null);
    return v == null ? porDefecto : Double.parseDouble(v);
  }

  /** Rechaza opciones mal escritas, que de otro modo se ignorarían en silencio. */
  public void comprobar() {
    for (String nombre : valores.keySet()) {
      if (!usadas.contains(nombre)) {
        throw new IllegalArgumentException("opción desconocida: --" + nombre);
      }
    }
  }
}
