package mainserver.camaras;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Una cámara asignada a esta instancia: lee su MJPEG (o pide JPEG por HTTP, D-28), muestrea y entrega frames decodificados al destino.
 *
 * <p><b>Hilos</b> (daemon, por cámara):
 * <ul>
 *   <li>{@code camara-N-lector-G}: conecta, lee JPEG, muestrea a {@code fpsMuestreo} y los deja en la cola.
 *       Reconecta con espera creciente si la cámara corta o deja de enviar (setSoTimeout).</li>
 *   <li>{@code camara-N-proceso-G}: toma de la cola, decodifica a gris y llama al {@link DestinoFrames}.</li>
 * </ul>
 * G es la generación del hilo. {@link ModuloCamaras} (su vigilante) llama a {@link #reiniciarLector()} o
 * {@link #reiniciarProceso()} si un hilo deja de avanzar: sube la generación, interrumpe al hilo viejo (y cierra
 * su socket) y arranca uno nuevo. El hilo viejo, al ver que su generación ya no es la vigente, termina sin
 * entregar nada más, aunque tarde en despertar.
 *
 * <p><b>Candados:</b> ninguno propio. La cola tiene el suyo ({@link ColaFrames}); el resto del estado compartido
 * con el vigilante y los monitores son campos {@code volatile} o atómicos que escribe un solo hilo.
 */
final class Camara {
  private final int id;
  private final UrlCamara url;
  private final ParametrosCamaras p;
  private final DestinoFrames destino;
  private final ColaFrames cola;

  private final AtomicInteger genLector = new AtomicInteger();
  private final AtomicInteger genProceso = new AtomicInteger();
  private volatile boolean activa;
  private volatile Thread hiloLector;
  private volatile Thread hiloProceso;
  private volatile LectorMjpeg lectorActual;

  // Señales para el vigilante (milisegundos de System.nanoTime()/1e6).
  private volatile long latidoLector;
  private volatile long inicioProceso;  // 0 si no está procesando un frame

  private volatile EstadoCamara.Conexion conexion = EstadoCamara.Conexion.CONECTANDO;
  private volatile String ultimoError = "";
  private volatile long ultimoFrameMs;
  private final AtomicLong leidos = new AtomicLong();
  private final AtomicLong aceptados = new AtomicLong();
  private final AtomicLong procesados = new AtomicLong();
  private final AtomicLong errores = new AtomicLong();
  private final AtomicLong reconexiones = new AtomicLong();
  private final AtomicLong reinicios = new AtomicLong();

  Camara(int id, UrlCamara url, ParametrosCamaras p, DestinoFrames destino) {
    this.id = id;
    this.url = url;
    this.p = p;
    this.destino = destino;
    this.cola = new ColaFrames(p.capacidadCola());
  }

  int id() {
    return id;
  }

  void iniciar() {
    activa = true;
    arrancarLector();
    arrancarProceso();
  }

  void detener() {
    activa = false;
    conexion = EstadoCamara.Conexion.DETENIDA;
    genLector.incrementAndGet();
    genProceso.incrementAndGet();
    cerrarLector();
    interrumpir(hiloLector);
    interrumpir(hiloProceso);
  }

  /** Devuelve true si reinició algún hilo. Lo llama solo el hilo vigilante. */
  boolean vigilar(long ahoraMs) {
    if (!activa) {
      return false;
    }
    boolean reinicio = false;
    if (ahoraMs - latidoLector > p.plazoLectorMs()) {
      reiniciarLector();
      reinicio = true;
    }
    long ini = inicioProceso;
    if (ini != 0 && ahoraMs - ini > p.plazoProcesoMs()) {
      reiniciarProceso();
      reinicio = true;
    }
    return reinicio;
  }

  void reiniciarLector() {
    reinicios.incrementAndGet();
    ultimoError = "vigilante: lector sin progreso, se reinicia";
    Thread viejo = hiloLector;
    cerrarLector();
    interrumpir(viejo);
    arrancarLector();
  }

  void reiniciarProceso() {
    reinicios.incrementAndGet();
    ultimoError = "vigilante: proceso atascado, se reinicia";
    Thread viejo = hiloProceso;
    interrumpir(viejo);
    arrancarProceso();
  }

  EstadoCamara estado(long ahoraMs) {
    long ult = ultimoFrameMs;
    return new EstadoCamara(id, url.toString(), conexion, leidos.get(), aceptados.get(), procesados.get(),
        cola.descartados(), errores.get(), reconexiones.get(), reinicios.get(), ult == 0 ? -1 : ahoraMs - ult,
        ultimoError);
  }

  ColaFrames cola() {
    return cola;
  }

  // ---------------------------------------------------------------------------------------------------------

  private void arrancarLector() {
    int g = genLector.incrementAndGet();
    latidoLector = ahora();
    Thread t = new Thread(() -> bucleLector(g), "camara-" + id + "-lector-" + g);
    t.setDaemon(true);
    hiloLector = t;
    t.start();
  }

  private void arrancarProceso() {
    int g = genProceso.incrementAndGet();
    inicioProceso = 0;
    Thread t = new Thread(() -> bucleProceso(g), "camara-" + id + "-proceso-" + g);
    t.setDaemon(true);
    hiloProceso = t;
    t.start();
  }

  private boolean vigenteLector(int g) {
    return activa && genLector.get() == g;
  }

  private boolean vigenteProceso(int g) {
    return activa && genProceso.get() == g;
  }

  private void bucleLector(int g) {
    long espera = p.esperaMinMs();
    int fallosSeguidos = 0;
    long periodoNs = (long) (1e9 / p.fpsMuestreo());
    long proximoNs = System.nanoTime();
    while (vigenteLector(g)) {
      latidoLector = ahora();
      long dormirMs = 0;  // solo con instantáneas: espera hasta la próxima petición
      try (LectorMjpeg lector = new LectorMjpeg(url, p.timeoutConexionMs(), p.timeoutLecturaMs(),
          p.maxBytesFrame())) {
        lectorActual = lector;
        if (!vigenteLector(g)) {
          return;
        }
        lector.conectar();
        if (lector.esInstantanea()) {
          // Cámara de JPEG por HTTP (D-28): una imagen por petición; se pide una por período de muestreo.
          byte[] jpeg = lector.siguienteJpeg();
          marcarFrame();
          fallosSeguidos = 0;
          espera = p.esperaMinMs();
          aceptados.incrementAndGet();
          cola.ofrecer(new ColaFrames.Frame(id, System.currentTimeMillis(), jpeg));
          long n = System.nanoTime();
          proximoNs = (n - proximoNs > periodoNs) ? n + periodoNs : proximoNs + periodoNs;
          dormirMs = Math.max(1, (proximoNs - System.nanoTime()) / 1_000_000L);
        } else {
          while (vigenteLector(g)) {
            byte[] jpeg = lector.siguienteJpeg();
            if (marcarFrame()) {
              fallosSeguidos = 0;
              espera = p.esperaMinMs();
            }
            long n = System.nanoTime();
            if (n - proximoNs >= 0) {
              // Muestreo: promedio de fpsMuestreo; tras una pausa larga no se recupera el atraso en ráfaga.
              proximoNs = (n - proximoNs > periodoNs) ? n + periodoNs : proximoNs + periodoNs;
              aceptados.incrementAndGet();
              cola.ofrecer(new ColaFrames.Frame(id, System.currentTimeMillis(), jpeg));
            }
          }
        }
      } catch (IOException | RuntimeException e) {
        if (!vigenteLector(g)) {
          return;
        }
        reconexiones.incrementAndGet();
        fallosSeguidos++;
        ultimoError = e.getClass().getSimpleName() + ": " + e.getMessage();
        conexion = fallosSeguidos >= p.fallosFueraDeLinea()
            ? EstadoCamara.Conexion.FUERA_DE_LINEA
            : EstadoCamara.Conexion.CONECTANDO;
        latidoLector = ahora();
        try {
          Thread.sleep(espera);
        } catch (InterruptedException ie) {
          return;  // detener() o el vigilante
        }
        espera = Math.min(espera * 2, p.esperaMaxMs());
      } finally {
        lectorActual = null;
      }
      if (dormirMs > 0) {
        try {
          Thread.sleep(dormirMs);
        } catch (InterruptedException e) {
          return;
        }
      }
    }
  }

  /** Registra un JPEG recibido. Devuelve {@code true} si la cámara vuelve a estar en línea. */
  private boolean marcarFrame() {
    latidoLector = ahora();
    leidos.incrementAndGet();
    ultimoFrameMs = latidoLector;
    if (conexion != EstadoCamara.Conexion.EN_LINEA) {
      conexion = EstadoCamara.Conexion.EN_LINEA;
      return true;
    }
    return false;
  }

  private void bucleProceso(int g) {
    while (vigenteProceso(g)) {
      ColaFrames.Frame f;
      try {
        f = cola.tomar(200);
      } catch (InterruptedException e) {
        return;
      }
      if (f == null || !vigenteProceso(g)) {
        continue;
      }
      inicioProceso = Math.max(1, ahora());
      try {
        ImagenGris img = ImagenGris.decodificar(f.jpeg());
        if (!vigenteProceso(g)) {
          return;
        }
        destino.recibir(id, f.horaMs(), img, f.jpeg());
        procesados.incrementAndGet();
      } catch (InterruptedException e) {
        return;
      } catch (Exception e) {
        errores.incrementAndGet();
        ultimoError = "proceso: " + e.getClass().getSimpleName() + ": " + e.getMessage();
      } finally {
        if (genProceso.get() == g) {
          inicioProceso = 0;
        }
      }
    }
  }

  private void cerrarLector() {
    LectorMjpeg l = lectorActual;
    if (l != null) {
      l.close();
    }
  }

  private static void interrumpir(Thread t) {
    if (t != null) {
      t.interrupt();
    }
  }

  static long ahora() {
    return System.nanoTime() / 1_000_000L;
  }
}
