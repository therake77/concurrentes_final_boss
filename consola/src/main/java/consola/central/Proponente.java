package consola.central;

import consola.protocolo.Esc;
import consola.protocolo.Lec;
import consola.protocolo.Trama;
import consola.protocolo.Tramas;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.List;

/**
 * Cliente mínimo que propone entradas {@code MANUAL_ENTRY} por {@code SUBMIT} (interfaces.md §2.2) para generar
 * confirmaciones: la consola lo usa como sonda al medir la recuperación y para el comando {@code proponer}.
 * Sigue los {@code REDIRECT}, y cambia de nodo si el actual no responde o contesta {@code ERROR 5}.
 *
 * <p>No es seguro para varios hilos: cada hilo usa su propia instancia (origen y seq propios). Cada instancia tiene
 * su {@code origen = admin-<8 hex>-<arranqueMs>} (interfaces.md §2.1), así que sus claves de idempotencia no chocan.
 */
public final class Proponente implements AutoCloseable {
    public static final int TIPO_MANUAL_ENTRY = 2;
    private static final int SUBMIT = 0x13, SUBMIT_OK = 0x14, REDIRECT = 0x12, ERROR = 0x01;

    private final List<Despliegue.Nodo> nodos;
    private final String origen;
    private long seq, reqId;
    private int actual;
    private Socket socket;
    private Tramas tramas;

    public Proponente(List<Despliegue.Nodo> nodos, String prefijo) {
        this.nodos = nodos;
        byte[] r = new byte[4];
        new SecureRandom().nextBytes(r);
        StringBuilder hex = new StringBuilder();
        for (byte b : r) hex.append(String.format("%02x", b));
        this.origen = "admin-" + hex + "-" + System.currentTimeMillis() + (prefijo.isEmpty() ? "" : "-" + prefijo);
    }

    /** Propone un {@code MANUAL_ENTRY} y devuelve su índice de log; falla si no se confirma antes de {@code plazoMs}. */
    public long proponer(String texto, long plazoMs) throws IOException {
        byte[] cuerpo = new Esc().str(texto).aBytes();
        long seqEntrada = ++seq;
        byte[] entrada = new Esc().u8(TIPO_MANUAL_ENTRY).str(origen).u64(seqEntrada).aBytes();
        byte[] sobre = concat(entrada, cuerpo);
        long fin = System.currentTimeMillis() + plazoMs;
        IOException ultimo = null;
        while (System.currentTimeMillis() < fin) {
            Despliegue.Nodo n = nodos.get(actual % nodos.size());
            try {
                if (socket == null) conectar(n);
                long req = ++reqId;
                tramas.escribir(SUBMIT, new Esc().u64(req).bytes(sobre).aBytes());
                while (true) {
                    Trama f = tramas.leer();
                    Lec l = new Lec(f.carga());
                    if (f.tipo() == SUBMIT_OK) {
                        if (l.u64() != req) continue;
                        return l.u64();
                    }
                    if (f.tipo() == REDIRECT) {
                        int id = l.u8();
                        cerrar();
                        int i = indiceDe(id);
                        actual = i >= 0 ? i : actual + 1;
                        break;
                    }
                    if (f.tipo() == ERROR) {
                        int codigo = l.u16();
                        cerrar();
                        actual++;
                        ultimo = new IOException("ERROR " + codigo + " del nodo " + n.id());
                        pausa(100);
                        break;
                    }
                    // EVENT u otras: se ignoran
                }
            } catch (IOException e) {
                cerrar();
                actual++;
                ultimo = e;
                pausa(100);
            }
        }
        throw new IOException("no se confirmó la entrada " + seqEntrada + " en " + plazoMs + " ms"
                + (ultimo == null ? "" : ": " + ultimo.getMessage()));
    }

    private void conectar(Despliegue.Nodo n) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(n.host(), n.puertoClientes()), 500);
            s.setSoTimeout(3000);
            s.setTcpNoDelay(true);
            tramas = new Tramas(s.getInputStream(), s.getOutputStream());
            socket = s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    private int indiceDe(int id) {
        for (int i = 0; i < nodos.size(); i++) if (nodos.get(i).id() == id) return i;
        return -1;
    }

    private static void pausa(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private void cerrar() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignorado) {
                // nada
            }
        }
        socket = null;
        tramas = null;
    }

    @Override
    public void close() {
        cerrar();
    }
}
