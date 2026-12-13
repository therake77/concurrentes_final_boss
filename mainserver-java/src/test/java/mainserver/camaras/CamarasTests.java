package mainserver.camaras;

import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.test;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import mainserver.T;

/** Pruebas del módulo de cámaras contra una cámara MJPEG falsa en 127.0.0.1. */
public final class CamarasTests {
  private CamarasTests() {
  }

  /** Parámetros con plazos cortos para que las pruebas de fallas terminen rápido. */
  static ParametrosCamaras rapidos(double fps) {
    return new ParametrosCamaras(fps, 2, 500, 400, 50, 200, 1500, 500, 100, 3, 1 << 20);
  }

  public static void main(String[] args) throws Exception {
    System.out.println("CamarasTests");

    test("UrlCamara interpreta direcciones válidas", () -> {
      eq(new UrlCamara("192.168.50.21", 8080, "/video"), UrlCamara.interpretar("http://192.168.50.21:8080/video"));
      eq(new UrlCamara("camara", 80, "/"), UrlCamara.interpretar("HTTP://camara"));
      eq(new UrlCamara("::1", 8081, "/videofeed"), UrlCamara.interpretar("http://[::1]:8081/videofeed"));
      eq("192.168.50.21:8080", UrlCamara.interpretar("http://192.168.50.21:8080/video").hostHttp());
    });

    test("UrlCamara rechaza direcciones inválidas", () -> {
      for (String s : new String[] {"https://x/video", "http://x:0/", "http://x:99999/", "http://u:p@x/",
          "http://x:abc/", "http://x/a b", "ftp://x"}) {
        boolean fallo = false;
        try {
          UrlCamara.interpretar(s);
        } catch (IllegalArgumentException e) {
          fallo = true;
        }
        check(fallo, "debió rechazar " + s);
      }
    });

    test("frontera: comillas y guiones declarados", () -> {
      eq("abc", LectorMjpeg.extraerFrontera("multipart/x-mixed-replace; boundary=abc"));
      eq("abc", LectorMjpeg.extraerFrontera("multipart/x-mixed-replace;boundary=\"--abc\""));
      eq("abc", LectorMjpeg.extraerFrontera("multipart/x-mixed-replace; boundary=--abc"));
    });

    test("LectorMjpeg con Content-Length", () -> leerTres(ServidorFalso.Modo.NORMAL, "frontera"));
    test("LectorMjpeg sin Content-Length (busca SOI/EOI)", () -> leerTres(ServidorFalso.Modo.SIN_LARGO, "frontera"));
    test("LectorMjpeg con frontera declarada \"--x\"", () -> leerTres(ServidorFalso.Modo.NORMAL, "\"--x\""));

    test("LectorMjpeg: HTTP 404 es error", () -> {
      try (ServidorFalso s = new ServidorFalso(ServidorFalso.Modo.HTTP_404, 10, 0, "f");
           LectorMjpeg l = new LectorMjpeg(UrlCamara.interpretar(s.url()), 1000, 1000, 1 << 20)) {
        boolean fallo = false;
        try {
          l.conectar();
        } catch (IOException e) {
          fallo = e.getMessage().contains("404");
        }
        check(fallo, "debió fallar con 404");
      }
    });

    test("ImagenGris: luma BT.601 de un JPEG de color plano", () -> {
      byte[] j = ServidorFalso.jpegColor(32, 16, new java.awt.Color(200, 100, 50));
      ImagenGris g = ImagenGris.decodificar(j);
      eq(32, g.ancho());
      eq(16, g.alto());
      int esperado = (77 * 200 + 150 * 100 + 29 * 50 + 128) >> 8;  // 124
      check(Math.abs(g.pixel(10, 8) - esperado) <= 4, "gris " + g.pixel(10, 8) + " vs " + esperado);
    });

    test("ImagenGris: bytes que no son imagen", () -> {
      boolean fallo = false;
      try {
        ImagenGris.decodificar(new byte[] {1, 2, 3});
      } catch (IOException e) {
        fallo = true;
      }
      check(fallo, "debió fallar");
    });

    test("ColaFrames descarta el más viejo", () -> {
      ColaFrames c = new ColaFrames(2);
      for (int i = 1; i <= 5; i++) {
        c.ofrecer(new ColaFrames.Frame(1, i, new byte[0]));
      }
      eq(2, c.tamano());
      eq(3L, c.descartados());
      eq(4L, c.tomar(0).horaMs());
      eq(5L, c.tomar(0).horaMs());
      eq(null, c.tomar(10));
    });

    test("muestreo: 20 fps de entrada, 4 fps al pipeline, cola acotada", () -> {
      AtomicInteger recibidos = new AtomicInteger();
      try (ServidorFalso s = new ServidorFalso(ServidorFalso.Modo.NORMAL, 20, 0, "f");
           ModuloCamaras m = new ModuloCamaras(rapidos(4), (cam, hora, img, jpeg) -> recibidos.incrementAndGet())) {
        m.agregar(7, s.url());
        Thread.sleep(2600);
        EstadoCamara e = m.estados().get(0);
        eq(EstadoCamara.Conexion.EN_LINEA, e.conexion());
        check(e.framesLeidos() >= 35, "leídos " + e.framesLeidos());
        check(e.framesAceptados() >= 8 && e.framesAceptados() <= 12, "aceptados " + e.framesAceptados());
        check(recibidos.get() >= 8, "recibidos " + recibidos.get());
        eq(0L, e.reiniciosVigilante());
      }
    });

    test("cámara de JPEG por HTTP (D-28): una petición por período, sin reconexiones", () -> {
      AtomicInteger recibidos = new AtomicInteger();
      try (ServidorFalso s = new ServidorFalso(ServidorFalso.Modo.INSTANTANEA, 20, 0, "f");
           ModuloCamaras m = new ModuloCamaras(rapidos(5), (cam, hora, img, jpeg) -> recibidos.incrementAndGet())) {
        m.agregar(3, s.url());
        Thread.sleep(2100);
        EstadoCamara e = m.estados().get(0);
        eq(EstadoCamara.Conexion.EN_LINEA, e.conexion());
        check(s.conexiones.get() >= 8 && s.conexiones.get() <= 13, "peticiones " + s.conexiones.get());
        check(recibidos.get() >= 8, "recibidos " + recibidos.get());
        eq(0L, e.reconexiones());
      }
    });

    test("la cámara corta la conexión: reconecta", () -> {
      AtomicInteger recibidos = new AtomicInteger();
      try (ServidorFalso s = new ServidorFalso(ServidorFalso.Modo.CORTAR, 20, 4, "f");
           ModuloCamaras m = new ModuloCamaras(rapidos(20), (cam, hora, img, jpeg) -> recibidos.incrementAndGet())) {
        m.agregar(1, s.url());
        esperar(() -> s.conexiones.get() >= 3 && recibidos.get() > 8, 5000, "no reconectó");
        check(m.estados().get(0).reconexiones() >= 2, "reconexiones");
      }
    });

    test("la cámara se congela sin cerrar: el timeout de lectura reconecta", () -> {
      try (ServidorFalso s = new ServidorFalso(ServidorFalso.Modo.CONGELAR, 20, 3, "f");
           ModuloCamaras m = new ModuloCamaras(rapidos(20), (cam, hora, img, jpeg) -> { })) {
        m.agregar(1, s.url());
        esperar(() -> s.conexiones.get() >= 2, 3000, "no reconectó tras congelarse");
        check(m.estados().get(0).ultimoError().contains("Timeout"), m.estados().get(0).ultimoError());
      }
    });

    test("cámara apagada: FUERA_DE_LINEA, y EN_LINEA al encenderse", () -> {
      int puerto;
      try (ServerSocket libre = new ServerSocket(0)) {
        puerto = libre.getLocalPort();
      }
      try (ModuloCamaras m = new ModuloCamaras(rapidos(10), (cam, hora, img, jpeg) -> { })) {
        m.agregar(3, "http://127.0.0.1:" + puerto + "/video");
        esperar(() -> m.estados().get(0).conexion() == EstadoCamara.Conexion.FUERA_DE_LINEA, 3000,
            "no pasó a FUERA_DE_LINEA");
        try (ServidorFalso s = new ServidorFalso(puerto, ServidorFalso.Modo.NORMAL, 10, 0, "f")) {
          esperar(() -> m.estados().get(0).conexion() == EstadoCamara.Conexion.EN_LINEA, 3000,
              "no volvió a EN_LINEA");
        }
      }
    });

    test("vigilante: proceso atascado (ignora interrupciones) se reemplaza", () -> {
      AtomicBoolean primero = new AtomicBoolean(true);
      AtomicBoolean liberar = new AtomicBoolean(false);
      AtomicInteger despues = new AtomicInteger();
      DestinoFrames atascado = (cam, hora, img, jpeg) -> {
        if (primero.getAndSet(false)) {
          while (!liberar.get()) {
            try {
              Thread.sleep(20);
            } catch (InterruptedException ignorada) {
              // simula código que no responde a interrupciones
            }
          }
          return;
        }
        despues.incrementAndGet();
      };
      try (ServidorFalso s = new ServidorFalso(ServidorFalso.Modo.NORMAL, 20, 0, "f");
           ModuloCamaras m = new ModuloCamaras(rapidos(10), atascado)) {
        m.agregar(1, s.url());
        esperar(() -> despues.get() >= 3, 4000, "el proceso no se reemplazó");
        check(m.estados().get(0).reiniciosVigilante() >= 1, "sin reinicios del vigilante");
      } finally {
        liberar.set(true);
      }
    });

    test("quitar detiene la cámara", () -> {
      try (ServidorFalso s = new ServidorFalso(ServidorFalso.Modo.NORMAL, 20, 0, "f");
           ModuloCamaras m = new ModuloCamaras(rapidos(10), (cam, hora, img, jpeg) -> { })) {
        m.agregar(1, s.url());
        esperar(() -> !m.estados().isEmpty() && m.estados().get(0).framesLeidos() > 0, 2000, "no leyó");
        check(m.quitar(1), "quitar devolvió false");
        check(!m.quitar(1), "quitar dos veces");
        check(m.estados().isEmpty(), "sigue en la lista");
        boolean fallo = false;
        try {
          m.agregar(2, "https://x/");
        } catch (IllegalArgumentException e) {
          fallo = true;
        }
        check(fallo, "agregar con dirección inválida debió fallar");
      }
    });

    System.out.println("CamarasTests: " + T.passed + " ok, " + T.failed + " fallidas");
    System.exit(T.failed == 0 ? 0 : 1);
  }

  private static void leerTres(ServidorFalso.Modo modo, String frontera) throws Exception {
    try (ServidorFalso s = new ServidorFalso(modo, 50, 0, frontera);
         LectorMjpeg l = new LectorMjpeg(UrlCamara.interpretar(s.url()), 1000, 1000, 1 << 20)) {
      l.conectar();
      for (int i = 0; i < 3; i++) {
        T.eq(s.jpeg(), l.siguienteJpeg());
      }
    }
  }

  private static void esperar(BooleanSupplier condicion, long plazoMs, String mensaje) throws InterruptedException {
    long fin = System.currentTimeMillis() + plazoMs;
    while (!condicion.getAsBoolean()) {
      if (System.currentTimeMillis() > fin) {
        throw new AssertionError(mensaje);
      }
      Thread.sleep(20);
    }
  }
}
