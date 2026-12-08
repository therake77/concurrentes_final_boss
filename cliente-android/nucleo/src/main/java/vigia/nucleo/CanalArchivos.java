package vigia.nucleo;

import java.io.Closeable;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * El puerto de archivos (interfaces.md §2.4): {@code FILE_PUT} y {@code FILE_GET} por una conexión que se reutiliza, y
 * otra instancia si la actual no responde. Adaptado del {@code FileClient} de Dog Messenger.
 *
 * <p><b>Hilos:</b> cada instancia de esta clase es de un solo hilo (cada hilo de descarga tiene la suya). Lo único
 * compartido es la posición preferida ({@code AtomicInteger}).
 */
public final class CanalArchivos implements Closeable {
    private final List<Direccion> instancias;
    private final Plazos plazos;
    private final AtomicInteger preferida;
    private Conexion conexion;
    private int conectada = -1;
    private long reqIds;

    public CanalArchivos(List<Direccion> instancias, Plazos plazos) {
        this(instancias, plazos, new AtomicInteger());
    }

    /** @param preferida posición en la lista de la instancia que conviene usar primero */
    public CanalArchivos(List<Direccion> instancias, Plazos plazos, AtomicInteger preferida) {
        if (instancias.isEmpty()) throw new IllegalArgumentException("no hay instancias");
        this.instancias = instancias;
        this.plazos = plazos;
        this.preferida = preferida;
    }

    /** Sube un blob de hasta 262 144 B. Devuelve en cuántas instancias quedó. */
    public int subir(byte[] sha, byte[] datos) throws IOException, ErrorRemoto {
        long id = ++reqIds;
        Trama t = pedir(Tipos.FILE_PUT, Mensajes.filePut(id, sha, datos), id, Tipos.FILE_PUT_OK);
        Lector l = new Lector(t.carga);
        l.u64();
        return l.u8();
    }

    /** Baja un blob y comprueba su SHA-256. {@code ERROR 10} si ninguna instancia lo tiene. */
    public byte[] bajar(byte[] sha) throws IOException, ErrorRemoto {
        long id = ++reqIds;
        Trama t = pedir(Tipos.FILE_GET, Mensajes.fileGet(id, sha), id, Tipos.FILE_DATA);
        Lector l = new Lector(t.carga);
        l.u64();
        l.sha();
        byte[] datos = l.bytes();
        if (!MessageDigest.isEqual(Hashes.sha256(datos), sha)) {
            throw new IOException("el blob recibido no coincide con su SHA-256");
        }
        return datos;
    }

    private Trama pedir(int tipo, byte[] carga, long reqId, int esperado) throws IOException, ErrorRemoto {
        IOException ultimo = null;
        ErrorRemoto sinCopias = null;
        int n = instancias.size();
        int desde = Math.floorMod(preferida.get(), n);
        // Si hay una conexión abierta, un primer intento con ella; puede haber caducado, así que luego viene la vuelta.
        for (int intento = conexion != null ? -1 : 0; intento < n; intento++) {
            int i = intento < 0 ? conectada : (desde + intento) % n;
            if (Thread.currentThread().isInterrupted()) break;
            try {
                if (conexion == null || conectada != i) {
                    close();
                    Direccion d = instancias.get(i);
                    conexion = Conexion.abrir(d.host, d.puertoArchivos, plazos.conexion, plazos.respuesta);
                    conectada = i;
                }
                conexion.enviar(tipo, carga);
                while (true) {
                    Trama t = conexion.leer();
                    if (t.tipo == Tipos.ERROR) {
                        Mensajes.Fallo f = Mensajes.error(t.carga);
                        if (f.reqId != reqId) continue;
                        if (f.codigo != ErrorRemoto.SIN_QUORUM) throw f.excepcion();
                        sinCopias = f.excepcion();
                        break;
                    }
                    if (t.tipo != esperado || new Lector(t.carga).u64() != reqId) continue;
                    preferida.set(i);
                    return t;
                }
            } catch (IOException e) {
                ultimo = e;
                close();
            }
        }
        if (sinCopias != null) throw sinCopias;
        throw ultimo != null ? ultimo : new IOException("ninguna instancia respondió");
    }

    @Override
    public void close() {
        if (conexion != null) conexion.close();
        conexion = null;
        conectada = -1;
    }
}
