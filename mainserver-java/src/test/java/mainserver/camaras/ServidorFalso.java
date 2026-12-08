package mainserver.camaras;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;

/**
 * Cámara MJPEG falsa para pruebas, con modos de falla. Hilos: uno que acepta y uno por conexión (daemon).
 */
final class ServidorFalso implements AutoCloseable {
  enum Modo { NORMAL, SIN_LARGO, CORTAR, CONGELAR, HTTP_404, INSTANTANEA }

  final ServerSocket servidor;
  final AtomicInteger conexiones = new AtomicInteger();
  private final Modo modo;
  private final double fps;
  private final int framesAntesDeFalla;
  private final String fronteraDeclarada;
  private final byte[] jpeg;
  private volatile boolean cerrado;

  ServidorFalso(Modo modo, double fps, int framesAntesDeFalla, String fronteraDeclarada) throws IOException {
    this(0, modo, fps, framesAntesDeFalla, fronteraDeclarada);
  }

  ServidorFalso(int puerto, Modo modo, double fps, int framesAntesDeFalla, String fronteraDeclarada)
      throws IOException {
    this.modo = modo;
    this.fps = fps;
    this.framesAntesDeFalla = framesAntesDeFalla;
    this.fronteraDeclarada = fronteraDeclarada;
    this.jpeg = jpegColor(64, 48, new Color(200, 100, 50));
    this.servidor = new ServerSocket();
    this.servidor.setReuseAddress(true);
    this.servidor.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), puerto));
    Thread t = new Thread(this::aceptar, "falso-aceptar");
    t.setDaemon(true);
    t.start();
  }

  String url() {
    return "http://127.0.0.1:" + servidor.getLocalPort() + "/video";
  }

  byte[] jpeg() {
    return jpeg;
  }

  static byte[] jpegColor(int w, int h, Color c) throws IOException {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(c);
    g.fillRect(0, 0, w, h);
    g.dispose();
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    ImageIO.write(img, "jpg", b);
    return b.toByteArray();
  }

  private void aceptar() {
    while (!cerrado) {
      try {
        Socket s = servidor.accept();
        conexiones.incrementAndGet();
        Thread t = new Thread(() -> atender(s), "falso-conexion");
        t.setDaemon(true);
        t.start();
      } catch (IOException e) {
        return;
      }
    }
  }

  private void atender(Socket s) {
    try (s) {
      InputStream in = s.getInputStream();
      // Descarta la petición hasta la línea vacía.
      int c;
      int estado = 0;
      while ((c = in.read()) != -1) {
        estado = (c == '\n') ? (estado == 1 ? 2 : 1) : (c == '\r' ? estado : 0);
        if (estado == 2) {
          break;
        }
      }
      OutputStream out = s.getOutputStream();
      if (modo == Modo.HTTP_404) {
        out.write("HTTP/1.0 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        return;
      }
      if (modo == Modo.INSTANTANEA) {
        out.write(("HTTP/1.0 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpeg.length + "\r\n\r\n")
            .getBytes(StandardCharsets.ISO_8859_1));
        out.write(jpeg);
        out.flush();
        return;
      }
      out.write(("HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=" + fronteraDeclarada
          + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
      String linea = "--" + fronteraDeclarada.replace("\"", "").replaceFirst("^--", "");
      long periodo = (long) (1000 / fps);
      for (int i = 0; !cerrado; i++) {
        if (i >= framesAntesDeFalla && modo == Modo.CORTAR) {
          return;
        }
        if (i >= framesAntesDeFalla && modo == Modo.CONGELAR) {
          while (!cerrado && !s.isClosed()) {
            Thread.sleep(50);  // conexión abierta, sin datos
          }
          return;
        }
        StringBuilder enc = new StringBuilder(linea).append("\r\nContent-Type: image/jpeg\r\n");
        if (modo != Modo.SIN_LARGO) {
          enc.append("Content-Length: ").append(jpeg.length).append("\r\n");
        }
        enc.append("\r\n");
        out.write(enc.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(jpeg);
        out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        Thread.sleep(periodo);
      }
    } catch (IOException | InterruptedException e) {
      // el cliente cerró
    }
  }

  @Override
  public void close() throws IOException {
    cerrado = true;
    servidor.close();
  }
}
