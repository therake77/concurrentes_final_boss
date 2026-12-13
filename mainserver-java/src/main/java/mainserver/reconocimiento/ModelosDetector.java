package mainserver.reconocimiento;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;
import mainserver.detector.Detector;
import mainserver.detector.DetectorNativo;

/**
 * Detectores del modelo vigente (D-37: el detector también se activa por el log, {@code MODEL_ACTIVE} de tipo 1).
 *
 * <p>El archivo CUBW lo trae {@code cargador} por su SHA-256 (caché local o {@code GET_MODEL}, ver
 * {@code ArchivosModelos}). Cada hilo de cámara toma un {@link Detector} con {@link #tomar} y lo devuelve con
 * {@link #devolver}: un handle nunca lo usan dos hilos a la vez (interfaces.md §6). Si el vigilante abandona un hilo
 * atascado dentro del detector, ese handle no vuelve y el hilo nuevo usa otro.
 *
 * <p><b>Hilos:</b> ninguno propio; la carga corre en el hilo del cargador. <b>Candados:</b> el monitor de la
 * instancia protege el modelo vigente ({@code sha}, {@code pesos}, {@code cargando}); la reserva de handles es una
 * cola concurrente.
 */
public final class ModelosDetector implements AutoCloseable {
  private final Function<byte[], CompletableFuture<byte[]>> cargador;
  private final String rutaBiblioteca;
  private final int maxCajas;
  private final ConcurrentLinkedQueue<Detector> libres = new ConcurrentLinkedQueue<>();

  private byte[] sha;
  private byte[] pesos;
  private byte[] cargando;
  /** Tras un fallo no se reintenta antes de esta hora ({@code System.nanoTime}), para no insistir en cada frame. */
  private long reintentarDesde;
  private volatile String error;

  /** Espera entre intentos de carga fallidos. */
  static final long ESPERA_REINTENTO_MS = 10_000;

  /**
   * @param rutaBiblioteca ruta de {@code libdetector} ({@code detector.lib}), o vacía para buscarla por nombre
   * @param cargador archivo CUBW de un SHA-256 (falla si no se consigue)
   */
  public ModelosDetector(String rutaBiblioteca, int maxCajas, Function<byte[], CompletableFuture<byte[]>> cargador) {
    this.rutaBiblioteca = rutaBiblioteca;
    this.maxCajas = maxCajas;
    this.cargador = cargador;
  }

  /** Motivo por el que no se puede detectar (biblioteca o modelo), o {@code null} si está bien. */
  public String error() {
    return error;
  }

  /** {@code true} si la biblioteca nativa no se pudo cargar: el módulo de cámaras no sirve (D-26). */
  public boolean bibliotecaRota() {
    String e = error;
    return e != null && e.startsWith("biblioteca");
  }

  /**
   * Un detector del modelo {@code shaVigente}, o {@code null} si todavía no está cargado (empieza a cargarlo).
   * Quien lo toma lo devuelve con {@link #devolver}.
   */
  public Detector tomar(byte[] shaVigente) {
    byte[] p;
    synchronized (this) {
      if (shaVigente == null) {
        return null;
      }
      if (!Arrays.equals(shaVigente, sha)) {
        iniciarCarga(shaVigente);
        return null;
      }
      p = pesos;
    }
    Detector d = libres.poll();
    if (d != null) {
      return d;
    }
    try {
      return new Detector(p, maxCajas);
    } catch (IllegalArgumentException e) {
      error = "modelo " + hex(shaVigente) + ": el detector rechazó los pesos";
      return null;
    }
  }

  /** Devuelve el detector a la reserva si sigue siendo del modelo vigente; si no, lo cierra. */
  public void devolver(byte[] shaUsado, Detector d) {
    if (d == null) {
      return;
    }
    boolean vigente;
    synchronized (this) {
      vigente = Arrays.equals(shaUsado, sha);
    }
    if (vigente) {
      libres.add(d);
    } else {
      d.close();
    }
  }

  private void iniciarCarga(byte[] nuevo) {
    if (Arrays.equals(nuevo, cargando) || System.nanoTime() - reintentarDesde < 0) {
      return;
    }
    try {
      DetectorNativo.cargar(rutaBiblioteca);
    } catch (UnsatisfiedLinkError | SecurityException e) {
      error = "biblioteca del detector: " + e.getMessage();
      reintentarDesde = System.nanoTime() + ESPERA_REINTENTO_MS * 1_000_000;
      return;
    }
    cargando = nuevo.clone();
    cargador.apply(nuevo).whenComplete((datos, err) -> {
      synchronized (this) {
        if (!Arrays.equals(nuevo, cargando)) {
          return;
        }
        cargando = null;
        if (err != null) {
          error = "modelo " + hex(nuevo) + ": " + err.getMessage();
          reintentarDesde = System.nanoTime() + ESPERA_REINTENTO_MS * 1_000_000;
          return;
        }
        sha = nuevo.clone();
        pesos = datos;
        error = null;
      }
      Detector viejo;
      while ((viejo = libres.poll()) != null) {
        viejo.close();
      }
      System.err.println("detector: modelo " + hex(nuevo) + " cargado (" + datos.length + " bytes)");
    });
  }

  @Override
  public void close() {
    Detector d;
    while ((d = libres.poll()) != null) {
      d.close();
    }
  }

  static String hex(byte[] b) {
    return b == null ? "-" : HexFormat.of().formatHex(b, 0, Math.min(8, b.length));
  }
}
