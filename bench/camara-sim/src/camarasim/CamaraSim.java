package camarasim;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;

/**
 * Simulador de cámaras IP para probar sin celulares: levanta c cámaras MJPEG en puertos consecutivos que sirven
 * en bucle los JPEG de una carpeta. Sirve para las pruebas del módulo de cámaras y para medir con c cámaras.
 *
 * <pre>
 *   java -cp build camarasim.CamaraSim --carpeta DIR [--fps 10] [--camaras 1] [--puerto-base 8081] [--host 0.0.0.0]
 *   java -cp build camarasim.CamaraSim --generar DIR [--n 100] [--ancho 640] [--alto 480]
 * </pre>
 *
 * <p>URL de cada cámara: {@code http://<host>:<puerto-base + i>/video} (i = 0..c-1).
 *
 * <p><b>Hilos:</b> el principal solo arranca los servidores y espera; cada {@link ServidorMjpeg} crea los suyos.
 */
public final class CamaraSim {
  private static final long MAX_BYTES_FRAMES = 512L * 1024 * 1024;

  private CamaraSim() {
  }

  public static void main(String[] args) throws Exception {
    Argumentos a = new Argumentos(args);
    if (a.tiene("--generar")) {
      Path dir = Path.of(a.texto("--generar", null));
      int n = a.entero("--n", 100);
      generar(dir, n, a.entero("--ancho", 640), a.entero("--alto", 480));
      System.out.println("generados " + n + " frames en " + dir);
      return;
    }
    String carpeta = a.texto("--carpeta", null);
    if (carpeta == null) {
      uso();
      System.exit(2);
    }
    double fps = Double.parseDouble(a.texto("--fps", "10"));
    int camaras = a.entero("--camaras", 1);
    int puertoBase = a.entero("--puerto-base", 8081);
    String host = a.texto("--host", "0.0.0.0");
    if (camaras < 1 || camaras > 1000) {
      throw new IllegalArgumentException("--camaras fuera de rango");
    }

    List<byte[]> frames = cargar(Path.of(carpeta));
    System.out.printf(Locale.ROOT, "%d frames cargados de %s; %d cámara(s) a %.1f fps%n",
        frames.size(), carpeta, camaras, fps);
    List<ServidorMjpeg> servidores = new ArrayList<>();
    for (int i = 0; i < camaras; i++) {
      ServidorMjpeg s = new ServidorMjpeg(i + 1, host, puertoBase + i, frames, fps);
      servidores.add(s);
    }
    // Una línea «url: …» por cámara y por dirección de esta PC: la que se registra en el panel de administración
    // (CAMERA_ADD). Nunca 0.0.0.0, que solo dice en qué interfaces se escucha.
    List<String> hosts = host.equals("0.0.0.0") ? direccionesLocales() : List.of(host);
    for (ServidorMjpeg s : servidores) {
      for (String h : hosts) {
        System.out.println("url: http://" + h + ":" + s.puerto() + "/video   (cámara " + s.id() + ")");
      }
    }
    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      for (ServidorMjpeg s : servidores) {
        try {
          s.close();
        } catch (IOException ignorada) {
          // se está apagando
        }
      }
    }));
    Thread.currentThread().join();
  }

  /**
   * Direcciones IPv4 de las interfaces activas de esta PC, sin loopback ni puentes virtuales (docker*, br-*, veth*,
   * virbr*), con las que otras PCs pueden alcanzarla; 127.0.0.1 si no hay ninguna.
   */
  static List<String> direccionesLocales() {
    List<String> salida = new ArrayList<>();
    try {
      for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) {
          continue;
        }
        String n = ni.getName();
        if (n.startsWith("docker") || n.startsWith("br-") || n.startsWith("veth") || n.startsWith("virbr")) {
          continue;
        }
        for (InetAddress d : Collections.list(ni.getInetAddresses())) {
          if (d instanceof Inet4Address) {
            salida.add(d.getHostAddress());
          }
        }
      }
    } catch (SocketException e) {
      System.err.println("no se pudieron leer las interfaces de red: " + e.getMessage());
    }
    if (salida.isEmpty()) {
      salida.add("127.0.0.1");
    }
    return salida;
  }

  private static void uso() {
    System.err.println("uso: CamaraSim --carpeta DIR [--fps 10] [--camaras 1] [--puerto-base 8081] [--host 0.0.0.0]");
    System.err.println("     CamaraSim --generar DIR [--n 100] [--ancho 640] [--alto 480]");
  }

  /** Carga los .jpg/.jpeg de la carpeta en orden alfabético. */
  static List<byte[]> cargar(Path dir) throws IOException {
    List<Path> archivos;
    try (Stream<Path> s = Files.list(dir)) {
      archivos = s.filter(p -> {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg");
      }).sorted().collect(Collectors.toList());
    }
    if (archivos.isEmpty()) {
      throw new IOException("no hay archivos .jpg en " + dir);
    }
    List<byte[]> frames = new ArrayList<>();
    long total = 0;
    for (Path p : archivos) {
      byte[] b = Files.readAllBytes(p);
      if (b.length < 4 || (b[0] & 0xFF) != 0xFF || (b[1] & 0xFF) != 0xD8) {
        System.err.println("se omite (no es JPEG): " + p);
        continue;
      }
      total += b.length;
      if (total > MAX_BYTES_FRAMES) {
        System.err.println("se alcanzó el límite de 512 MiB; se usan " + frames.size() + " frames");
        break;
      }
      frames.add(b);
    }
    if (frames.isEmpty()) {
      throw new IOException("ningún JPEG válido en " + dir);
    }
    return frames;
  }

  /**
   * Genera frames sintéticos: fondo con degradado, una figura que se mueve y el número de frame. No contienen
   * rostros reales; para eso se usa una carpeta con frames de video grabado.
   */
  static void generar(Path dir, int n, int ancho, int alto) throws IOException {
    if (n < 1 || ancho < 32 || alto < 32 || ancho > 4096 || alto > 4096) {
      throw new IllegalArgumentException("parámetros de generación fuera de rango");
    }
    Files.createDirectories(dir);
    for (int i = 0; i < n; i++) {
      BufferedImage img = new BufferedImage(ancho, alto, BufferedImage.TYPE_INT_RGB);
      Graphics2D g = img.createGraphics();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setPaint(new GradientPaint(0, 0, new Color(40, 60, 90), ancho, alto, new Color(150, 160, 140)));
      g.fillRect(0, 0, ancho, alto);
      double t = 2 * Math.PI * i / n;
      int r = alto / 6;
      int cx = (int) (ancho / 2 + Math.cos(t) * ancho / 3);
      int cy = (int) (alto / 2 + Math.sin(t) * alto / 4);
      g.setColor(new Color(225, 190, 160));
      g.fillOval(cx - r, cy - (int) (r * 1.25), 2 * r, (int) (2.5 * r));
      g.setColor(new Color(40, 30, 30));
      g.fillOval(cx - r / 2 - r / 8, cy - r / 3, r / 4, r / 6);
      g.fillOval(cx + r / 2 - r / 8, cy - r / 3, r / 4, r / 6);
      g.setStroke(new BasicStroke(Math.max(2, r / 15f)));
      g.drawArc(cx - r / 2, cy + r / 4, r, r / 2, 200, 140);
      g.setColor(Color.WHITE);
      g.setFont(new Font(Font.MONOSPACED, Font.BOLD, Math.max(12, alto / 24)));
      g.drawString(String.format(Locale.ROOT, "frame %04d", i), 10, alto - 12);
      g.dispose();
      File f = dir.resolve(String.format(Locale.ROOT, "frame-%04d.jpg", i)).toFile();
      if (!ImageIO.write(img, "jpg", f)) {
        throw new IOException("no hay codificador JPEG disponible");
      }
    }
  }

  /** Lectura mínima de argumentos {@code --nombre valor}. */
  private static final class Argumentos {
    private final String[] args;

    Argumentos(String[] args) {
      this.args = args;
    }

    boolean tiene(String nombre) {
      for (String s : args) {
        if (s.equals(nombre)) {
          return true;
        }
      }
      return false;
    }

    String texto(String nombre, String porDefecto) {
      for (int i = 0; i < args.length - 1; i++) {
        if (args[i].equals(nombre)) {
          return args[i + 1];
        }
      }
      return porDefecto;
    }

    int entero(String nombre, int porDefecto) {
      String v = texto(nombre, null);
      return v == null ? porDefecto : Integer.parseInt(v);
    }
  }
}
