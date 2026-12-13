package mainserver.reconocimiento;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Filtro temporal de una cámara (D-15, arquitectura.md §6 paso 5 y §11):
 *
 * <ul>
 *   <li><b>Confirmación:</b> una persona cuenta si aparece en al menos {@code confirmar} de los últimos
 *       {@code ventana} frames procesados de la cámara (2 de 3).
 *   <li><b>Un evento por (cámara, persona):</b> después del evento, silencio mientras siga a la vista; el reloj se
 *       reinicia cada vez que se la ve, así que se vuelve a registrar solo si desaparece más de {@code tMs}.
 *   <li><b>Desconocidos:</b> no tienen id; se agrupan en pistas por superposición de cajas (IoU ≥
 *       {@code iouDesconocidos}) con la pista vista en alguno de los frames de la ventana.
 *   <li><b>Modo sin filtro</b> (D-15, solo para mediciones): toda cara de todo frame produce evento.
 * </ul>
 *
 * <p><b>Candado:</b> el monitor de la instancia. Lo llama el hilo de proceso de su cámara; si el vigilante lo
 * reemplaza mientras el viejo sigue dentro, el candado evita que se mezclen.
 */
public final class FiltroTemporal {
  /** Una cara reconocida en un frame. {@code personaId} 0 = desconocido. */
  public record Cara(int x, int y, int ancho, int alto, int personaId, float similitud) {}

  private static final class Pista {
    long ultimaVista;
    long ultimoFrame;
    int mascara;
    boolean activa;
    Cara caja;
  }

  private final long tMs;
  private final int confirmar;
  private final int ventana;
  private final double iouDesconocidos;
  private final boolean sinFiltro;
  private final Map<Integer, Pista> conocidas = new HashMap<>();
  private final List<Pista> desconocidas = new ArrayList<>();
  private long frame;

  public FiltroTemporal(long tMs, int confirmar, int ventana, double iouDesconocidos, boolean sinFiltro) {
    if (tMs < 0 || ventana < 1 || ventana > 30 || confirmar < 1 || confirmar > ventana) {
      throw new IllegalArgumentException("parámetros del filtro inválidos");
    }
    this.tMs = tMs;
    this.confirmar = confirmar;
    this.ventana = ventana;
    this.iouDesconocidos = iouDesconocidos;
    this.sinFiltro = sinFiltro;
  }

  /** Valores de arquitectura.md §11: T = 15 s, 2 de los últimos 3 frames, IoU 0,3. */
  public static FiltroTemporal porDefecto(boolean sinFiltro) {
    return new FiltroTemporal(15_000, 2, 3, 0.3, sinFiltro);
  }

  /**
   * Procesa las caras de un frame (también un frame sin caras, que cuenta para la ventana). Devuelve los índices de
   * {@code caras} que producen evento, en orden.
   */
  public synchronized List<Integer> procesar(long ahoraMs, List<Cara> caras) {
    frame++;
    List<Integer> eventos = new ArrayList<>();
    if (sinFiltro) {
      for (int i = 0; i < caras.size(); i++) {
        eventos.add(i);
      }
      return eventos;
    }
    // Una persona conocida cuenta una vez por frame: la caja de mayor similitud.
    Map<Integer, Integer> mejorPorPersona = new HashMap<>();
    List<Integer> sinId = new ArrayList<>();
    for (int i = 0; i < caras.size(); i++) {
      Cara c = caras.get(i);
      if (c.personaId() == 0) {
        sinId.add(i);
        continue;
      }
      Integer previa = mejorPorPersona.get(c.personaId());
      if (previa == null || caras.get(previa).similitud() < c.similitud()) {
        mejorPorPersona.put(c.personaId(), i);
      }
    }
    for (Map.Entry<Integer, Integer> e : mejorPorPersona.entrySet()) {
      Pista p = conocidas.computeIfAbsent(e.getKey(), k -> new Pista());
      if (ver(p, ahoraMs, caras.get(e.getValue()))) {
        eventos.add(e.getValue());
      }
    }
    List<Pista> usadas = new ArrayList<>();
    for (int i : sinId) {
      Cara c = caras.get(i);
      Pista mejor = null;
      double mejorIou = iouDesconocidos;
      for (Pista p : desconocidas) {
        if (usadas.contains(p) || frame - p.ultimoFrame > ventana) {
          continue;
        }
        double iou = iou(p.caja, c);
        if (iou >= mejorIou) {
          mejor = p;
          mejorIou = iou;
        }
      }
      if (mejor == null) {
        mejor = new Pista();
        desconocidas.add(mejor);
      }
      usadas.add(mejor);
      if (ver(mejor, ahoraMs, c)) {
        eventos.add(i);
      }
    }
    eventos.sort(null);
    olvidar(ahoraMs);
    return eventos;
  }

  /** Marca la pista como vista en este frame; {@code true} si corresponde un evento. */
  private boolean ver(Pista p, long ahoraMs, Cara c) {
    boolean otraAparicion = p.ultimoFrame != 0 && ahoraMs - p.ultimaVista > tMs;
    if (otraAparicion) {
      p.activa = false; // desapareció más de T: es otra aparición y se confirma de nuevo
    }
    long salto = p.ultimoFrame == 0 || otraAparicion ? ventana : frame - p.ultimoFrame;
    p.mascara = salto >= ventana ? 1 : ((p.mascara << salto) | 1) & ((1 << ventana) - 1);
    p.ultimoFrame = frame;
    p.ultimaVista = ahoraMs;
    p.caja = c;
    if (!p.activa && Integer.bitCount(p.mascara) >= confirmar) {
      p.activa = true;
      return true;
    }
    return false;
  }

  /** Quita las pistas que ya no pueden producir eventos ni confirmar, para no crecer sin límite. */
  private void olvidar(long ahoraMs) {
    conocidas.values().removeIf(p -> ahoraMs - p.ultimaVista > tMs && frame - p.ultimoFrame > ventana);
    for (Iterator<Pista> it = desconocidas.iterator(); it.hasNext(); ) {
      Pista p = it.next();
      if (ahoraMs - p.ultimaVista > tMs && frame - p.ultimoFrame > ventana) {
        it.remove();
      }
    }
  }

  static double iou(Cara a, Cara b) {
    long ix = Math.max(0, Math.min(a.x() + a.ancho(), b.x() + b.ancho()) - Math.max(a.x(), b.x()));
    long iy = Math.max(0, Math.min(a.y() + a.alto(), b.y() + b.alto()) - Math.max(a.y(), b.y()));
    long inter = ix * iy;
    long union = (long) a.ancho() * a.alto() + (long) b.ancho() * b.alto() - inter;
    return union <= 0 ? 0 : (double) inter / union;
  }
}
