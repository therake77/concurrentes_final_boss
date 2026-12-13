package mainserver.monitor;

import java.io.PrintStream;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Monitor del log en la consola ({@code --sin-ventana}, D-36), para PCs sin entorno gráfico: una línea por entrada
 * aplicada y, cada 10 s, el estado del nodo. No muestra video.
 *
 * <p><b>Hilos:</b> {@code monitor-consola} (daemon) imprime lo que el aplicador encola; así una consola lenta no
 * frena el aplicador. <b>Candados:</b> ninguno; la cola es concurrente.
 */
public final class MonitorConsola {
  private final Fuente fuente;
  private final PrintStream out;
  private final LinkedBlockingQueue<Fuente.Entrada> cola = new LinkedBlockingQueue<>(100_000);

  public MonitorConsola(Fuente fuente, PrintStream out) {
    this.fuente = fuente;
    this.out = out;
  }

  public void iniciar() {
    for (Fuente.Entrada e : fuente.recientes(20)) {
      cola.offer(e);
    }
    fuente.alAplicar(cola::offer);
    Thread t = new Thread(this::correr, "monitor-consola");
    t.setDaemon(true);
    t.start();
  }

  private void correr() {
    long proximoEstado = 0;
    try {
      while (true) {
        Fuente.Entrada e = cola.poll(1, java.util.concurrent.TimeUnit.SECONDS);
        if (e != null) {
          out.println(linea(fuente, e));
        }
        if (System.currentTimeMillis() >= proximoEstado) {
          out.println("[monitor] " + fuente.estadoNodo());
          proximoEstado = System.currentTimeMillis() + 10_000;
        }
      }
    } catch (InterruptedException e) {
      // cerrando
    }
  }

  static String linea(Fuente f, Fuente.Entrada e) {
    ResumenEntrada.Texto t = ResumenEntrada.resumir(e.bytes(), e.resultado(), f::nombre, f::nombreCamara);
    return "[log] #" + e.indice() + " " + t.tipo() + " " + t.resumen() + " (" + t.origen() + ") → " + t.resultado();
  }
}
