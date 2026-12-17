package camarasim;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Una cámara IP simulada: HTTP escrito a mano sobre {@link ServerSocket} que sirve MJPEG
 * ({@code multipart/x-mixed-replace}), como las apps de cámara IP de los celulares.
 *
 * <p>Rutas: {@code /video} y {@code /videofeed} (flujo MJPEG), {@code /shot.jpg} (un solo frame). Otra ruta: 404.
 *
 * <p>El frame que se sirve depende solo del reloj ({@code (ahora - inicio) · fps}), así que varios clientes de la
 * misma cámara ven el mismo frame en el mismo instante, como en una cámara en vivo.
 *
 * <p><b>Hilos:</b> uno que acepta conexiones ({@code camara-N-aceptar}) y uno por cliente conectado
 * ({@code camara-N-cliente-K}). Todos son daemon. <b>Candados:</b> ninguno; la lista de frames es inmutable
 * después del arranque y cada hilo de cliente escribe solo en su socket.
 */
public final class ServidorMjpeg implements AutoCloseable {
  static final String LIMITE = "camarasimfrontera";
  private static final int MAX_ENCABEZADO = 8192;

  private final int id;
  private final List<byte[]> frames;
  private final double fps;
  private final long inicioNanos = System.nanoTime();
  private final ServerSocket servidor;
  private final AtomicInteger clientes = new AtomicInteger();
  private volatile boolean cerrado;

  public ServidorMjpeg(int id, String host, int puerto, List<byte[]> frames, double fps) throws IOException {
    if (frames.isEmpty()) {
      throw new IllegalArgumentException("se necesita al menos un frame");
    }
    if (!(fps > 0 && fps <= 120)) {
      throw new IllegalArgumentException("fps fuera de rango: " + fps);
    }
    this.id = id;
    this.frames = List.copyOf(frames);
    this.fps = fps;
    this.servidor = new ServerSocket();
    this.servidor.setReuseAddress(true);
    this.servidor.bind(new InetSocketAddress(host, puerto));
    Thread t = new Thread(this::aceptar, "camara-" + id + "-aceptar");
    t.setDaemon(true);
    t.start();
  }

  public int id() {
    return id;
  }

  public int puerto() {
    return servidor.getLocalPort();
  }

  public int clientesConectados() {
    return clientes.get();
  }

  @Override
  public void close() throws IOException {
    cerrado = true;
    servidor.close();
  }

  private void aceptar() {
    int k = 0;
    while (!cerrado) {
      try {
        Socket s = servidor.accept();
        Thread t = new Thread(() -> atender(s), "camara-" + id + "-cliente-" + (k++));
        t.setDaemon(true);
        t.start();
      } catch (IOException e) {
        if (!cerrado) {
          System.err.println("camara " + id + ": error al aceptar: " + e.getMessage());
        }
      }
    }
  }

  private void atender(Socket s) {
    clientes.incrementAndGet();
    try (s) {
      s.setSoTimeout(5000);
      s.setTcpNoDelay(true);
      InputStream in = new BufferedInputStream(s.getInputStream());
      String ruta = leerRuta(in);
      OutputStream out = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);
      if (ruta == null) {
        return;
      }
      int q = ruta.indexOf('?');
      if (q >= 0) {
        ruta = ruta.substring(0, q);
      }
      switch (ruta) {
        case "/video":
        case "/videofeed":
          transmitir(out);
          break;
        case "/shot.jpg":
          byte[] f = frames.get(indiceActual());
          escribir(out, "HTTP/1.0 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.length
              + "\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n");
          out.write(f);
          out.flush();
          break;
        default:
          escribir(out, "HTTP/1.0 404 Not Found\r\nContent-Type: text/plain\r\nContent-Length: 10\r\n"
              + "Connection: close\r\n\r\nno existe\n");
          out.flush();
      }
    } catch (SocketException e) {
      // el cliente cerró la conexión: normal
    } catch (IOException e) {
      if (!cerrado) {
        System.err.println("camara " + id + ": " + e.getMessage());
      }
    } finally {
      clientes.decrementAndGet();
    }
  }

  /** Lee la línea de petición y descarta los encabezados. Devuelve la ruta, o null si la petición no es válida. */
  private static String leerRuta(InputStream in) throws IOException {
    String peticion = leerLinea(in);
    if (peticion == null) {
      return null;
    }
    String linea;
    int total = peticion.length();
    while ((linea = leerLinea(in)) != null && !linea.isEmpty()) {
      total += linea.length();
      if (total > MAX_ENCABEZADO) {
        return null;
      }
    }
    String[] partes = peticion.split(" ");
    if (partes.length < 2 || !partes[0].equals("GET")) {
      return null;
    }
    return partes[1];
  }

  private static String leerLinea(InputStream in) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    int c;
    while ((c = in.read()) != -1) {
      if (c == '\n') {
        break;
      }
      if (c != '\r') {
        b.write(c);
      }
      if (b.size() > MAX_ENCABEZADO) {
        return null;
      }
    }
    if (c == -1 && b.size() == 0) {
      return null;
    }
    return b.toString(StandardCharsets.ISO_8859_1);
  }

  private void transmitir(OutputStream out) throws IOException {
    escribir(out, "HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=" + LIMITE
        + "\r\nCache-Control: no-cache\r\nPragma: no-cache\r\nConnection: close\r\n\r\n");
    long periodo = (long) (1_000_000_000L / fps);
    long siguiente = System.nanoTime();
    while (!cerrado) {
      byte[] f = frames.get(indiceActual());
      escribir(out, "--" + LIMITE + "\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.length + "\r\n\r\n");
      out.write(f);
      escribir(out, "\r\n");
      out.flush();
      siguiente += periodo;
      long espera = siguiente - System.nanoTime();
      if (espera > 0) {
        try {
          Thread.sleep(espera / 1_000_000L, (int) (espera % 1_000_000L));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      } else {
        siguiente = System.nanoTime();  // el cliente es lento: no se acumula atraso
      }
    }
  }

  private int indiceActual() {
    long transcurrido = System.nanoTime() - inicioNanos;
    long n = (long) (transcurrido / 1e9 * fps);
    return (int) (n % frames.size());
  }

  private static void escribir(OutputStream out, String s) throws IOException {
    out.write(s.getBytes(StandardCharsets.ISO_8859_1));
  }
}
