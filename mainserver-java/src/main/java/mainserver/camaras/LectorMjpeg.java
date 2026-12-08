package mainserver.camaras;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Cliente HTTP de cámaras escrito a mano sobre {@link Socket}: pide la ruta por HTTP/1.0 (sin chunked) y entrega los
 * JPEG del flujo {@code multipart/x-mixed-replace} uno por uno. Si la respuesta es {@code image/jpeg}, es una
 * <b>instantánea</b> (D-28: cámaras que sirven JPEG por HTTP): entrega esa única imagen y {@link #esInstantanea()}
 * avisa a quien lee que debe volver a pedirla a la frecuencia de muestreo.
 *
 * <p>Separa las partes por {@code Content-Length}. Si una parte no lo trae, o la respuesta no declara frontera,
 * busca los marcadores JPEG SOI ({@code FF D8}) y EOI ({@code FF D9}). Limitación conocida de ese modo: un JPEG con
 * miniatura EXIF incrustada tiene un EOI interno y se cortaría antes de tiempo.
 *
 * <p>Todas las lecturas tienen plazo ({@code setSoTimeout}): un servidor que deja de enviar sin cerrar la conexión
 * produce {@link java.net.SocketTimeoutException}. No es seguro entre hilos: lo usa solo el hilo lector de su
 * cámara; {@link #close()} sí puede llamarse desde otro hilo para desbloquearlo.
 */
public final class LectorMjpeg implements AutoCloseable {
  private static final int MAX_LINEA = 8192;
  private static final int MAX_ENCABEZADOS = 64;
  private static final int MAX_LINEAS_ANTES_DE_FRONTERA = 64;

  private final UrlCamara url;
  private final int timeoutConexionMs;
  private final int timeoutLecturaMs;
  private final int maxBytesFrame;
  private final Socket socket = new Socket();
  private InputStream in;
  private String frontera;  // sin guiones iniciales; null si no hay
  private boolean instantanea;
  private boolean instantaneaEntregada;
  private int largoCuerpo = -1;  // Content-Length de la respuesta, si lo trae

  public LectorMjpeg(UrlCamara url, int timeoutConexionMs, int timeoutLecturaMs, int maxBytesFrame) {
    this.url = url;
    this.timeoutConexionMs = timeoutConexionMs;
    this.timeoutLecturaMs = timeoutLecturaMs;
    this.maxBytesFrame = maxBytesFrame;
  }

  /** Conecta, envía la petición y lee los encabezados de la respuesta. */
  public void conectar() throws IOException {
    socket.connect(new InetSocketAddress(url.host(), url.puerto()), timeoutConexionMs);
    socket.setSoTimeout(timeoutLecturaMs);
    socket.setTcpNoDelay(true);
    OutputStream out = socket.getOutputStream();
    String peticion = "GET " + url.ruta() + " HTTP/1.0\r\nHost: " + url.hostHttp()
        + "\r\nUser-Agent: mainserver\r\nAccept: */*\r\nConnection: close\r\n\r\n";
    out.write(peticion.getBytes(StandardCharsets.ISO_8859_1));
    out.flush();
    in = new BufferedInputStream(socket.getInputStream(), 64 * 1024);

    String estado = leerLinea();
    String[] partes = estado.split(" ", 3);
    if (partes.length < 2 || !partes[0].startsWith("HTTP/")) {
      throw new IOException("respuesta no es HTTP: " + recortar(estado));
    }
    if (!partes[1].equals("200")) {
      throw new IOException("la cámara respondió HTTP " + partes[1]);
    }
    String tipo = null;
    for (int i = 0; ; i++) {
      if (i > MAX_ENCABEZADOS) {
        throw new IOException("demasiados encabezados");
      }
      String linea = leerLinea();
      if (linea.isEmpty()) {
        break;
      }
      int dp = linea.indexOf(':');
      if (dp <= 0) {
        continue;
      }
      String nombre = linea.substring(0, dp).trim().toLowerCase(Locale.ROOT);
      String valor = linea.substring(dp + 1).trim();
      if (nombre.equals("content-type")) {
        tipo = valor;
      } else if (nombre.equals("content-length")) {
        try {
          largoCuerpo = Integer.parseInt(valor);
        } catch (NumberFormatException e) {
          largoCuerpo = -1;  // se ignora; una instantánea sin largo se lee buscando SOI y EOI
        }
      } else if (nombre.equals("transfer-encoding") && !valor.equalsIgnoreCase("identity")) {
        throw new IOException("Transfer-Encoding no soportado: " + valor);
      }
    }
    if (tipo != null && tipo.toLowerCase(Locale.ROOT).startsWith("multipart/")) {
      frontera = extraerFrontera(tipo);
    } else if (tipo != null && tipo.toLowerCase(Locale.ROOT).startsWith("image/jpeg")) {
      instantanea = true;
      if (largoCuerpo == 0 || largoCuerpo > maxBytesFrame) {
        throw new IOException("Content-Length fuera de rango: " + largoCuerpo);
      }
    } else if (tipo != null && !tipo.toLowerCase(Locale.ROOT).startsWith("image/jpeg")
        && !tipo.toLowerCase(Locale.ROOT).startsWith("application/octet-stream")) {
      throw new IOException("Content-Type no es MJPEG: " + recortar(tipo));
    }
  }

  /** Lee el siguiente JPEG completo del flujo. */
  public byte[] siguienteJpeg() throws IOException {
    if (in == null) {
      throw new IllegalStateException("falta conectar()");
    }
    if (instantanea) {
      if (instantaneaEntregada) {
        throw new EOFException("la instantánea ya se leyó; hay que volver a pedirla");
      }
      instantaneaEntregada = true;
      return leerInstantanea();
    }
    if (frontera == null) {
      return escanearJpeg();
    }
    // Saltar hasta la línea de frontera (puede haber líneas vacías del CRLF anterior).
    for (int i = 0; ; i++) {
      if (i > MAX_LINEAS_ANTES_DE_FRONTERA) {
        throw new IOException("no aparece la frontera del multipart");
      }
      String linea = leerLinea().trim();
      if (linea.isEmpty()) {
        continue;
      }
      String sinGuiones = sinGuionesIniciales(linea);
      if (sinGuiones.equals(frontera + "--")) {
        throw new EOFException("la cámara terminó el flujo");
      }
      if (sinGuiones.equals(frontera)) {
        break;
      }
    }
    int largo = -1;
    for (int i = 0; ; i++) {
      if (i > MAX_ENCABEZADOS) {
        throw new IOException("demasiados encabezados en la parte");
      }
      String linea = leerLinea();
      if (linea.isEmpty()) {
        break;
      }
      int dp = linea.indexOf(':');
      if (dp > 0 && linea.substring(0, dp).trim().equalsIgnoreCase("content-length")) {
        try {
          largo = Integer.parseInt(linea.substring(dp + 1).trim());
        } catch (NumberFormatException e) {
          throw new IOException("Content-Length inválido");
        }
        if (largo <= 0 || largo > maxBytesFrame) {
          throw new IOException("Content-Length fuera de rango: " + largo);
        }
      }
    }
    if (largo < 0) {
      return escanearJpeg();
    }
    byte[] jpeg = in.readNBytes(largo);
    if (jpeg.length != largo) {
      throw new EOFException("parte truncada");
    }
    if (largo < 2 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
      throw new IOException("la parte no es un JPEG");
    }
    return jpeg;
  }

  /** {@code true} si la respuesta es una sola imagen {@code image/jpeg} (válido después de {@link #conectar()}). */
  public boolean esInstantanea() {
    return instantanea;
  }

  private byte[] leerInstantanea() throws IOException {
    if (largoCuerpo < 0) {
      return escanearJpeg();
    }
    byte[] jpeg = in.readNBytes(largoCuerpo);
    if (jpeg.length != largoCuerpo) {
      throw new EOFException("imagen truncada");
    }
    if (largoCuerpo < 2 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
      throw new IOException("la respuesta no es un JPEG");
    }
    return jpeg;
  }

  /** Busca SOI y copia hasta EOI inclusive. */
  private byte[] escanearJpeg() throws IOException {
    int previo = -1;
    int saltados = 0;
    while (true) {
      int c = leerByte();
      if (previo == 0xFF && c == 0xD8) {
        break;
      }
      previo = c;
      if (++saltados > maxBytesFrame) {
        throw new IOException("no se encontró el inicio de un JPEG");
      }
    }
    ByteArrayOutputStream jpeg = new ByteArrayOutputStream(64 * 1024);
    jpeg.write(0xFF);
    jpeg.write(0xD8);
    previo = -1;
    while (true) {
      int c = leerByte();
      jpeg.write(c);
      if (previo == 0xFF && c == 0xD9) {
        return jpeg.toByteArray();
      }
      if (jpeg.size() > maxBytesFrame) {
        throw new IOException("JPEG más grande que el máximo");
      }
      previo = c;
    }
  }

  private int leerByte() throws IOException {
    int c = in.read();
    if (c < 0) {
      throw new EOFException("la cámara cerró la conexión");
    }
    return c;
  }

  private String leerLinea() throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    while (true) {
      int c = leerByte();
      if (c == '\n') {
        break;
      }
      if (c != '\r') {
        b.write(c);
      }
      if (b.size() > MAX_LINEA) {
        throw new IOException("línea HTTP demasiado larga");
      }
    }
    return b.toString(StandardCharsets.ISO_8859_1);
  }

  static String extraerFrontera(String contentType) throws IOException {
    for (String param : contentType.split(";")) {
      String p = param.trim();
      if (p.toLowerCase(Locale.ROOT).startsWith("boundary=")) {
        String v = p.substring("boundary=".length()).trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
          v = v.substring(1, v.length() - 1);
        }
        // Algunas cámaras declaran la frontera con los guiones incluidos y otras no: se comparan sin guiones
        // iniciales de ambos lados.
        v = sinGuionesIniciales(v);
        if (v.isEmpty()) {
          break;
        }
        return v;
      }
    }
    throw new IOException("multipart sin boundary");
  }

  private static String sinGuionesIniciales(String s) {
    int i = 0;
    while (i < s.length() && s.charAt(i) == '-') {
      i++;
    }
    return s.substring(i);
  }

  private static String recortar(String s) {
    return s.length() > 80 ? s.substring(0, 80) + "…" : s;
  }

  @Override
  public void close() {
    try {
      socket.close();
    } catch (IOException ignorada) {
      // cerrar es de mejor esfuerzo
    }
  }
}
