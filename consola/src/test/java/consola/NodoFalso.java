package consola;

import consola.protocolo.Esc;
import consola.protocolo.Lec;
import consola.protocolo.Trama;
import consola.protocolo.Tramas;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Un MainServer de mentira para las pruebas: responde {@code STATE_REQ} con un {@code STATE_RESP} y {@code SUBMIT}
 * con {@code SUBMIT_OK}. Su estado lo fija la prueba; {@link #cerrar()} simula que el nodo muere.
 */
final class NodoFalso implements AutoCloseable {
    final int id;
    final ServerSocket servidor;
    volatile int estado = 1, rol, idLider;
    volatile long epoca = 1;
    final AtomicLong commit = new AtomicLong();
    volatile byte[] hash = new byte[32];
    volatile boolean aceptaSubmit = true;

    NodoFalso(int id) throws IOException {
        this.id = id;
        this.servidor = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(this::aceptar, "nodo-falso-" + id);
        t.setDaemon(true);
        t.start();
    }

    int puerto() {
        return servidor.getLocalPort();
    }

    private void aceptar() {
        while (!servidor.isClosed()) {
            try {
                Socket s = servidor.accept();
                Thread t = new Thread(() -> atender(s), "nodo-falso-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void atender(Socket s) {
        try (s) {
            Tramas t = new Tramas(s.getInputStream(), s.getOutputStream());
            while (true) {
                Trama f = t.leer();
                if (f.tipo() == 0x04) {
                    t.escribir(0x05, new Esc().u8(id).str("java").u8(2).str("c1").u8(estado).u8(rol).u64(epoca).u32(0)
                            .u8(idLider).u64(commit.get()).u64(commit.get()).bytes(hash).u16(0).aBytes());
                } else if (f.tipo() == 0x13) {
                    long req = new Lec(f.carga()).u64();
                    if (!aceptaSubmit) {
                        t.escribir(0x01, new Esc().u16(5).u64(req).str("sin quórum").aBytes());
                    } else {
                        long idx = commit.incrementAndGet();
                        t.escribir(0x14, new Esc().u64(req).u64(idx).aBytes());
                    }
                }
            }
        } catch (IOException e) {
            // cerrado
        }
    }

    @Override
    public void close() {
        cerrar();
    }

    void cerrar() {
        try {
            servidor.close();
        } catch (IOException ignorado) {
            // nada
        }
    }
}
