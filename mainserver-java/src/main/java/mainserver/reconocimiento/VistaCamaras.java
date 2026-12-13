package mainserver.reconocimiento;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lo que el pipeline deja para el monitor de video (D-29, D-36) y para las mediciones (D-31): el último frame
 * procesado de cada cámara con sus cajas y nombres, y contadores por cámara.
 *
 * <p>El monitor lee copias inmutables y nunca frena el pipeline. <b>Candados:</b> el último frame de cada cámara es
 * una referencia en un mapa concurrente; los contadores son atómicos; las latencias de cada cámara tienen su propio
 * candado (el de {@link Latencias}); las muestras de latencia para el CSV van en una cola concurrente acotada.
 */
public final class VistaCamaras {
  /** Una caja para dibujar: {@code personaId} 0 = desconocido; {@code evento} si produjo una detección. */
  public record Caja(int x, int y, int ancho, int alto, int personaId, String nombre, float similitud,
      boolean evento) {}

  /** Último frame procesado de una cámara. {@code nota}: por qué no hay nombres (sin modelo, IA ocupada…). */
  public record Fotograma(int camara, long horaMs, byte[] jpeg, int ancho, int alto, List<Caja> cajas, String nota) {}

  /** Contadores de una cámara desde que la atiende esta instancia. */
  public static final class Contadores {
    public final AtomicLong procesados = new AtomicLong();
    public final AtomicLong conCaras = new AtomicLong();
    public final AtomicLong sinIA = new AtomicLong();
    public final AtomicLong eventos = new AtomicLong();
    public final AtomicLong propuestas = new AtomicLong();
    public final AtomicLong confirmadas = new AtomicLong();
    public final AtomicLong fallidas = new AtomicLong();
    public final Latencias latencias = new Latencias(4096);
  }

  /** Últimas latencias frame → commit en ms (ventana circular) para p50 y p99. */
  public static final class Latencias {
    private final long[] v;
    private int n;
    private int siguiente;

    Latencias(int capacidad) {
      v = new long[capacidad];
    }

    public synchronized void agregar(long ms) {
      v[siguiente] = ms;
      siguiente = (siguiente + 1) % v.length;
      n = Math.min(n + 1, v.length);
    }

    /** Percentil {@code p} (0–1) de las latencias guardadas, o -1 si no hay. */
    public synchronized long percentil(double p) {
      if (n == 0) {
        return -1;
      }
      long[] c = Arrays.copyOf(v, n);
      Arrays.sort(c);
      return c[(int) Math.min(n - 1, Math.round(p * (n - 1)))];
    }

    /** Vacía la ventana (al empezar una medición). */
    public synchronized void vaciar() {
      n = 0;
      siguiente = 0;
    }
  }

  /** Una latencia frame → commit: {@code horaMs} es la hora del commit. */
  public record Muestra(long horaMs, int camara, long latenciaMs) {}

  /** Tope de muestras sin escribir (si el CSV no se escribe, se descartan las nuevas). */
  static final int MAX_MUESTRAS = 200_000;

  private final Map<Integer, Fotograma> ultimos = new ConcurrentHashMap<>();
  private final ConcurrentLinkedQueue<Muestra> muestras = new ConcurrentLinkedQueue<>();
  private final AtomicInteger pendientes = new AtomicInteger();
  private final Map<Integer, Contadores> contadores = new ConcurrentHashMap<>();

  public void publicar(Fotograma f) {
    ultimos.put(f.camara(), f);
  }

  public Contadores contadores(int camara) {
    return contadores.computeIfAbsent(camara, k -> new Contadores());
  }

  /** La cámara dejó de ser de esta instancia: deja de mostrarse. Los contadores se conservan. */
  public void quitar(int camara) {
    ultimos.remove(camara);
  }

  /** Últimos frames, por cámara. */
  public List<Fotograma> fotogramas() {
    return new ArrayList<>(new TreeMap<>(ultimos).values());
  }

  /** Registra la latencia de una DETECTION confirmada: para el p50/p99 del monitor y para el CSV (D-31). */
  public void latencia(int camara, long horaCommitMs, long ms) {
    contadores(camara).latencias.agregar(ms);
    if (pendientes.incrementAndGet() <= MAX_MUESTRAS) {
      muestras.add(new Muestra(horaCommitMs, camara, ms));
    } else {
      pendientes.decrementAndGet();
    }
  }

  /** Saca las muestras pendientes, en orden de llegada. */
  public List<Muestra> sacarMuestras() {
    List<Muestra> r = new ArrayList<>();
    for (Muestra m; (m = muestras.poll()) != null; ) {
      pendientes.decrementAndGet();
      r.add(m);
    }
    return r;
  }

  public Map<Integer, Contadores> todosLosContadores() {
    return new TreeMap<>(contadores);
  }
}
