package barrido;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import mainserver.config.ClusterConfig;
import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import mainserver.wire.MessageType;
import mainserver.wire.Sobre;
import mainserver.wire.WireReader;
import mainserver.wire.WireWriter;

/**
 * Cliente mínimo del puerto de clientes de MainServer ({@code interfaces.md} §2) para el barrido: propone
 * entradas con {@code SUBMIT} siguiendo {@code REDIRECT}, lee {@code CATALOG} y se suscribe a {@code EVENT}.
 *
 * <p><b>Hilos:</b> el que llama, más {@code barrido-eventos} (daemon) si se suscribe; este solo agrega a una cola
 * concurrente.
 */
final class Cluster implements AutoCloseable {
  static final int CAMERA_ADD = 6, CAMERA_REMOVE = 7, DETECTION = 1;

  /** Un EVENT recibido: hora de llegada, índice y tipo de entrada. */
  record Evento(long horaMs, long indice, int tipo) {}

  private final List<ClusterConfig.NodeAddress> nodos;
  private final String origen;
  private long seq;
  private long reqId;
  private int actual;
  private Socket suscripcion;
  final ConcurrentLinkedQueue<Evento> eventos = new ConcurrentLinkedQueue<>();

  Cluster(ClusterConfig cfg) {
    this.nodos = cfg.nodes;
    this.origen = "barrido-" + System.currentTimeMillis();
  }

  /** Propone una entrada y espera su índice. Reintenta en otros nodos hasta 40 veces. */
  long proponer(int tipo, byte[] cuerpo) throws IOException, InterruptedException {
    byte[] entrada = new Sobre(tipo, origen, ++seq, cuerpo).codificar();
    Exception ultimo = null;
    for (int intento = 0; intento < 40; intento++) {
      ClusterConfig.NodeAddress n = nodos.get(actual);
      try (Socket s = conectar(n, 5000)) {
        FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
        long r = ++reqId;
        c.write(MessageType.SUBMIT, new WireWriter().u64(r).bytes(entrada).toBytes());
        while (true) {
          Frame f = c.read();
          if (f.type == MessageType.EVENT) continue;
          WireReader rd = new WireReader(f.payload);
          if (f.type == MessageType.SUBMIT_OK) {
            if (rd.u64() != r) continue;
            return rd.u64();
          }
          if (f.type == MessageType.REDIRECT) {
            int lider = rd.u8();
            actual = indice(lider);
            break;
          }
          if (f.type == MessageType.ERROR) {
            ultimo = new IOException("ERROR " + rd.u16() + " del nodo " + n.id);
            actual = (actual + 1) % nodos.size();
            Thread.sleep(200);
            break;
          }
        }
      } catch (IOException e) {
        ultimo = e;
        actual = (actual + 1) % nodos.size();
        Thread.sleep(200);
      }
    }
    throw new IOException("no se confirmó la entrada: " + ultimo);
  }

  /** Cámaras del catálogo: id → URL. */
  Map<Integer, String> camaras() throws IOException {
    IOException ultimo = null;
    for (int i = 0; i < nodos.size(); i++) {
      ClusterConfig.NodeAddress n = nodos.get((actual + i) % nodos.size());
      try (Socket s = conectar(n, 5000)) {
        FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
        c.write(MessageType.CATALOG_REQ, new WireWriter().u64(++reqId).toBytes());
        Frame f;
        do {
          f = c.read();
        } while (f.type == MessageType.EVENT);
        if (f.type != MessageType.CATALOG) throw new IOException("CATALOG_REQ respondió el tipo " + f.type);
        WireReader r = new WireReader(f.payload);
        r.u64();
        r.u64();
        r.u32();
        r.u32();
        int np = r.u16();
        for (int k = 0; k < np; k++) {
          r.u32();
          r.str();
        }
        Map<Integer, String> cams = new TreeMap<>();
        int nc = r.u16();
        for (int k = 0; k < nc; k++) {
          int id = r.u16();
          String url = r.str();
          r.str();
          cams.put(id, url);
        }
        return cams;
      } catch (IOException e) {
        ultimo = e;
      }
    }
    throw new IOException("ningún nodo respondió CATALOG: " + ultimo);
  }

  /** Índice confirmado de un nodo (STATE_REQ, campo {@code confirmado}). */
  long confirmado(ClusterConfig.NodeAddress n) throws IOException {
    try (Socket s = conectar(n, 3000)) {
      FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
      c.write(MessageType.STATE_REQ, new byte[0]);
      Frame f;
      do {
        f = c.read();
      } while (f.type == MessageType.EVENT);
      WireReader r = new WireReader(f.payload);
      r.u8();
      r.str();
      r.u8();
      r.str();
      r.u8();
      r.u8();
      r.u64();
      r.u32();
      r.u8();
      return r.u64();
    }
  }

  /** Se suscribe a los EVENT nuevos (desde el confirmado actual) en el primer nodo que responda. */
  void suscribir() throws IOException {
    IOException ultimo = null;
    for (ClusterConfig.NodeAddress n : nodos) {
      try {
        long desde = confirmado(n) + 1;
        Socket s = conectar(n, 0);
        FrameCodec c = new FrameCodec(s.getInputStream(), s.getOutputStream());
        c.write(MessageType.SUBSCRIBE, new WireWriter().u64(++reqId).u64(desde).toBytes());
        suscripcion = s;
        Thread t = new Thread(() -> {
          try {
            while (true) {
              Frame f = c.read();
              if (f.type != MessageType.EVENT) continue;
              WireReader r = new WireReader(f.payload);
              long indice = r.u64();
              byte[] e = r.bytes();
              eventos.add(new Evento(System.currentTimeMillis(), indice, e.length == 0 ? 0 : e[0] & 0xFF));
            }
          } catch (IOException e) {
            System.err.println("barrido: se cortó la suscripción a EVENT del nodo " + n.id + ": " + e.getMessage());
          }
        }, "barrido-eventos");
        t.setDaemon(true);
        t.start();
        System.out.println("barrido: suscrito a EVENT en el nodo " + n.id + " desde el índice " + desde);
        return;
      } catch (IOException e) {
        ultimo = e;
      }
    }
    throw new IOException("no se pudo suscribir a ningún nodo: " + ultimo);
  }

  /** Saca los eventos recibidos hasta ahora. */
  List<Evento> sacarEventos() {
    List<Evento> r = new ArrayList<>();
    for (Evento e; (e = eventos.poll()) != null; ) r.add(e);
    return r;
  }

  private Socket conectar(ClusterConfig.NodeAddress n, int lecturaMs) throws IOException {
    Socket s = new Socket();
    try {
      s.connect(new InetSocketAddress(n.host, n.clientPort), 2000);
      s.setSoTimeout(lecturaMs);
      return s;
    } catch (IOException e) {
      s.close();
      throw e;
    }
  }

  private int indice(int id) {
    for (int i = 0; i < nodos.size(); i++) if (nodos.get(i).id == id) return i;
    return (actual + 1) % nodos.size();
  }

  @Override
  public void close() throws IOException {
    if (suscripcion != null) suscripcion.close();
  }
}
