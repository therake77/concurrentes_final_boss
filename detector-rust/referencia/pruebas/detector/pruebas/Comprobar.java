package detector.pruebas;

/** Mini-marco de pruebas: cuenta aciertos y fallos sin bibliotecas. */
public final class Comprobar {
  private static int pasadas;
  private static int fallidas;

  private Comprobar() {
  }

  public interface Prueba {
    void correr() throws Exception;
  }

  public static void prueba(String nombre, Prueba p) {
    try {
      p.correr();
      pasadas++;
      System.out.println("  ok     " + nombre);
    } catch (Throwable t) {
      fallidas++;
      System.out.println("  FALLO  " + nombre + ": " + t);
      for (StackTraceElement e : t.getStackTrace()) {
        if (e.getClassName().startsWith("detector.pruebas") && !e.getClassName().endsWith("Comprobar")) {
          System.out.println("           en " + e);
          break;
        }
      }
    }
  }

  public static void cierto(boolean condicion, String mensaje) {
    if (!condicion) {
      throw new AssertionError(mensaje);
    }
  }

  public static void rechaza(Prueba p, String mensaje) {
    try {
      p.correr();
    } catch (IllegalArgumentException e) {
      return;
    } catch (Exception e) {
      throw new AssertionError(mensaje + ": excepción inesperada " + e);
    }
    throw new AssertionError(mensaje + ": se aceptó");
  }

  public static void terminar() {
    System.out.println(pasadas + " pruebas pasadas, " + fallidas + " fallidas");
    System.exit(fallidas == 0 ? 0 : 1);
  }
}
