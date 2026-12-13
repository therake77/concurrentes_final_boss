package mainserver.camaras;

import java.util.Locale;

/** Dirección HTTP de una cámara: {@code http://host[:puerto][/ruta]}. Se interpreta a mano (sin java.net.URL). */
public record UrlCamara(String host, int puerto, String ruta) {

  public UrlCamara {
    if (host == null || host.isEmpty()) {
      throw new IllegalArgumentException("host vacío");
    }
    if (puerto < 1 || puerto > 65535) {
      throw new IllegalArgumentException("puerto fuera de rango: " + puerto);
    }
    if (ruta == null || !ruta.startsWith("/")) {
      throw new IllegalArgumentException("la ruta debe empezar con /");
    }
    for (char c : (host + ruta).toCharArray()) {
      if (c <= ' ' || c == 0x7F) {
        throw new IllegalArgumentException("la dirección tiene espacios o caracteres de control");
      }
    }
  }

  public static UrlCamara interpretar(String texto) {
    String s = texto.trim();
    String prefijo = "http://";
    if (!s.toLowerCase(Locale.ROOT).startsWith(prefijo)) {
      throw new IllegalArgumentException("solo se admite http://: " + texto);
    }
    s = s.substring(prefijo.length());
    int barra = s.indexOf('/');
    String autoridad = barra < 0 ? s : s.substring(0, barra);
    String ruta = barra < 0 ? "/" : s.substring(barra);
    if (autoridad.contains("@")) {
      throw new IllegalArgumentException("no se admiten credenciales en la dirección");
    }
    String host;
    int puerto = 80;
    if (autoridad.startsWith("[")) {  // IPv6 literal
      int cierre = autoridad.indexOf(']');
      if (cierre < 0) {
        throw new IllegalArgumentException("IPv6 sin cerrar: " + texto);
      }
      host = autoridad.substring(1, cierre);
      String resto = autoridad.substring(cierre + 1);
      if (resto.startsWith(":")) {
        puerto = puerto(resto.substring(1), texto);
      } else if (!resto.isEmpty()) {
        throw new IllegalArgumentException("dirección inválida: " + texto);
      }
    } else {
      int dosPuntos = autoridad.lastIndexOf(':');
      if (dosPuntos >= 0) {
        host = autoridad.substring(0, dosPuntos);
        puerto = puerto(autoridad.substring(dosPuntos + 1), texto);
      } else {
        host = autoridad;
      }
    }
    return new UrlCamara(host, puerto, ruta);
  }

  private static int puerto(String s, String texto) {
    try {
      return Integer.parseInt(s);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("puerto inválido en " + texto);
    }
  }

  /** Valor del encabezado Host. */
  public String hostHttp() {
    String h = host.contains(":") ? "[" + host + "]" : host;
    return puerto == 80 ? h : h + ":" + puerto;
  }

  @Override
  public String toString() {
    return "http://" + hostHttp() + ruta;
  }
}
