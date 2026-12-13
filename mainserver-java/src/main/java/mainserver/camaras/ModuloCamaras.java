package mainserver.camaras;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Módulo de cámaras de un {@code MainServer} (arquitectura.md §2.2 y §6, D-14, D-26): atiende las cámaras que le
 * tocan y entrega sus frames, muestreados y en gris, a un {@link DestinoFrames}.
 *
 * <p>Qué cámaras le tocan lo decide la máquina de estados (D-12, {@code CAMERA_ADD}/{@code CAMERA_REMOVE} y las
 * instancias vivas); quien aplique el log llama a {@link #agregar} y {@link #quitar}. Este módulo no conoce el log.
 *
 * <p><b>Hilos:</b> dos por cámara (ver {@link Camara}) y un vigilante ({@code camaras-vigilante}, daemon) que cada
 * {@code intervaloVigilanteMs} revisa que lector y proceso de cada cámara avancen y reinicia el que se pase del
 * plazo (D-26, caso 2).
 *
 * <p><b>Candados:</b> {@code camaras} es un {@link ConcurrentHashMap}; {@code synchronized (this)} serializa
 * agregar, quitar y cerrar, para que una cámara no se agregue y se quite a la vez.
 */
public final class ModuloCamaras implements AutoCloseable {
  private final ParametrosCamaras p;
  private final DestinoFrames destino;
  private final ConcurrentHashMap<Integer, Camara> camaras = new ConcurrentHashMap<>();
  private final Thread vigilante;
  private volatile boolean cerrado;

  public ModuloCamaras(ParametrosCamaras p, DestinoFrames destino) {
    this.p = p;
    this.destino = destino;
    this.vigilante = new Thread(this::vigilar, "camaras-vigilante");
    this.vigilante.setDaemon(true);
    this.vigilante.start();
  }

  /** Empieza a atender la cámara. Falla si el id ya está o la dirección no es válida. */
  public synchronized void agregar(int camara, String direccion) {
    if (cerrado) {
      throw new IllegalStateException("módulo de cámaras cerrado");
    }
    UrlCamara url = UrlCamara.interpretar(direccion);
    if (camaras.containsKey(camara)) {
      throw new IllegalArgumentException("la cámara " + camara + " ya está asignada");
    }
    Camara c = new Camara(camara, url, p, destino);
    camaras.put(camara, c);
    c.iniciar();
  }

  /** Deja de atender la cámara. Devuelve false si no estaba. */
  public synchronized boolean quitar(int camara) {
    Camara c = camaras.remove(camara);
    if (c == null) {
      return false;
    }
    c.detener();
    return true;
  }

  public List<EstadoCamara> estados() {
    long ahora = Camara.ahora();
    List<EstadoCamara> l = new ArrayList<>();
    for (Camara c : camaras.values()) {
      l.add(c.estado(ahora));
    }
    l.sort(Comparator.comparingInt(EstadoCamara::camara));
    return l;
  }

  @Override
  public synchronized void close() {
    cerrado = true;
    vigilante.interrupt();
    for (Camara c : camaras.values()) {
      c.detener();
    }
    camaras.clear();
  }

  private void vigilar() {
    while (!cerrado) {
      try {
        Thread.sleep(p.intervaloVigilanteMs());
      } catch (InterruptedException e) {
        return;
      }
      long ahora = Camara.ahora();
      for (Camara c : camaras.values()) {
        try {
          if (c.vigilar(ahora)) {
            System.err.println("camaras: el vigilante reinició un hilo de la cámara " + c.id());
          }
        } catch (RuntimeException e) {
          System.err.println("camaras: error del vigilante con la cámara " + c.id() + ": " + e);
        }
      }
    }
  }
}
