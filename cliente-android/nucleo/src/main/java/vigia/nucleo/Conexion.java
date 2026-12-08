package vigia.nucleo;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Una conexión TCP ({@code java.net.Socket}) con tramas.
 *
 * <p><b>Hilos:</b> lee un solo hilo (el dueño). {@link #enviar} puede llamarse desde varios: el candado
 * {@code candadoEscritura} evita que dos tramas se mezclen. {@link #close} puede llamarse desde cualquiera y desbloquea
 * la lectura.
 */
public final class Conexion implements Closeable {
    private final Socket socket;
    private final DataInputStream entrada;
    private final OutputStream salida;
    private final Object candadoEscritura = new Object();

    private Conexion(Socket socket) throws IOException {
        this.socket = socket;
        this.entrada = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 64 * 1024));
        this.salida = socket.getOutputStream();
    }

    public static Conexion abrir(String host, int puerto, int plazoConexionMs, int plazoLecturaMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, puerto), plazoConexionMs);
            s.setTcpNoDelay(true);
            s.setSoTimeout(plazoLecturaMs);
            return new Conexion(s);
        } catch (IOException | RuntimeException e) {
            try {
                s.close();
            } catch (IOException ignorado) {
                // ya cerrada
            }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("dirección inválida " + host + ":" + puerto + ": " + e.getMessage(), e);
        }
    }

    /** Plazo de cada lectura; si vence sin que llegue nada, {@code SocketTimeoutException} y la conexión no sirve más. */
    public void plazoLectura(int ms) throws IOException {
        socket.setSoTimeout(ms);
    }

    public void enviar(int tipo, byte[] carga) throws IOException {
        byte[] trama = Trama.codificar(tipo, carga);
        synchronized (candadoEscritura) {
            salida.write(trama);
            salida.flush();
        }
    }

    public Trama leer() throws IOException {
        return Trama.leer(entrada);
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignorado) {
            // ya cerrada
        }
    }
}
