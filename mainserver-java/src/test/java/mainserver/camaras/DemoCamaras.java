package mainserver.camaras;

import java.util.Locale;

/**
 * Demostración manual del módulo de cámaras: se conecta a las URL dadas y muestra el estado cada segundo.
 *
 * <pre>
 *   ./build.sh run mainserver.camaras.DemoCamaras [segundos] http://127.0.0.1:8081/video http://...
 * </pre>
 */
public final class DemoCamaras {
  private DemoCamaras() {
  }

  public static void main(String[] args) throws Exception {
    int segundos = 10;
    int desde = 0;
    if (args.length > 0 && args[0].matches("\\d+")) {
      segundos = Integer.parseInt(args[0]);
      desde = 1;
    }
    try (ModuloCamaras m = new ModuloCamaras(ParametrosCamaras.porDefecto(), (cam, hora, img, jpeg) -> { })) {
      for (int i = desde; i < args.length; i++) {
        m.agregar(i - desde + 1, args[i]);
      }
      for (int s = 1; s <= segundos; s++) {
        Thread.sleep(1000);
        for (EstadoCamara e : m.estados()) {
          System.out.printf(Locale.ROOT,
              "t=%2ds cam %d %-14s leídos=%4d aceptados=%3d procesados=%3d descartados=%2d reconexiones=%d%n",
              s, e.camara(), e.conexion(), e.framesLeidos(), e.framesAceptados(), e.framesProcesados(),
              e.framesDescartados(), e.reconexiones());
        }
      }
    }
  }
}
