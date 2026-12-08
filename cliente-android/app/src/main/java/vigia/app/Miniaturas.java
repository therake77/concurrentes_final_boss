package vigia.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.util.LruCache;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import vigia.nucleo.CargadorFrames;
import vigia.nucleo.Entradas;
import vigia.nucleo.Fila;
import vigia.nucleo.Hashes;
import vigia.nucleo.Imagenes;

/**
 * Miniaturas de los rostros, recortadas en el dispositivo del frame con la caja (D-14), y decodificación de frames
 * completos. Caché acotada en bytes.
 *
 * <p><b>Hilos:</b> {@code miniaturas}, con una cola de 32: si se llena se descarta lo más viejo (la fila lo vuelve a
 * pedir cuando se dibuja); y {@code ampliado}, para el frame completo, que nunca se descarta. {@code LruCache} es segura
 * entre hilos; {@code enCurso} es un conjunto concurrente.
 */
final class Miniaturas {
    private static final int LADO = 192;

    interface Frame {
        /** En el hilo de la interfaz: el frame decodificado, o {@code null} y el motivo. */
        void listo(Bitmap b, String error);
    }

    private final Handler ui;
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String clave, Bitmap b) {
            return b.getByteCount();
        }
    };
    private final Set<String> enCurso = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor hilo = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new LinkedBlockingDeque<>(32), r -> {
                Thread t = new Thread(r, "miniaturas");
                t.setDaemon(true);
                return t;
            }, (tarea, ejecutor) -> {
                Runnable vieja = ejecutor.getQueue().poll();
                if (vieja instanceof Tarea) enCurso.remove(((Tarea) vieja).clave);
                ejecutor.execute(tarea);
            });
    private final ExecutorService ampliado = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ampliado");
        t.setDaemon(true);
        return t;
    });
    private volatile CargadorFrames cargador;
    /** Se llama en el hilo de la interfaz cuando hay una miniatura nueva. */
    private Runnable alListo;

    private static final class Tarea implements Runnable {
        final String clave;
        final Runnable cuerpo;

        Tarea(String clave, Runnable cuerpo) {
            this.clave = clave;
            this.cuerpo = cuerpo;
        }

        @Override
        public void run() {
            cuerpo.run();
        }
    }

    Miniaturas(Handler ui) {
        this.ui = ui;
    }

    void usar(CargadorFrames nuevo) {
        cargador = nuevo;
        enCurso.clear();
    }

    void alListo(Runnable r) {
        alListo = r;
    }

    static String clave(Fila f) {
        Entradas.Caja c = f.caja();
        return Hashes.hex(f.deteccion.frame) + ':' + c.x + ',' + c.y + ',' + c.ancho + ',' + c.alto;
    }

    /** La miniatura si ya está; si no, la prepara y avisa con {@link #alListo}. */
    Bitmap obtener(Fila f) {
        String clave = clave(f);
        Bitmap b = cache.get(clave);
        if (b != null || !enCurso.add(clave)) return b;
        cargador.pedir(f.deteccion.frame, (datos, error) -> {
            if (datos == null) {
                enCurso.remove(clave);
                return;
            }
            hilo.execute(new Tarea(clave, () -> {
                Bitmap mini = recortar(datos, f.caja());
                if (mini != null) cache.put(clave, mini);
                enCurso.remove(clave);
                if (mini != null) {
                    ui.post(() -> {
                        if (alListo != null) alListo.run();
                    });
                }
            }));
        });
        return null;
    }

    /** El frame completo, para la vista ampliada. */
    void frame(byte[] sha, Frame receptor) {
        cargador.pedir(sha, (datos, error) -> {
            if (datos == null) {
                ui.post(() -> receptor.listo(null, error));
                return;
            }
            ampliado.execute(() -> {
                Bitmap b = BitmapFactory.decodeByteArray(datos, 0, datos.length);
                ui.post(() -> receptor.listo(b, b == null ? "el frame no es una imagen" : null));
            });
        });
    }

    private static Bitmap recortar(byte[] jpeg, Entradas.Caja c) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap frame = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
        if (frame == null) return null;
        int[] r = Imagenes.recorteRostro(frame.getWidth(), frame.getHeight(), c.x, c.y, c.ancho, c.alto);
        Bitmap cara = Bitmap.createBitmap(frame, r[0], r[1], r[2], r[3]);
        int lado = Math.min(LADO, r[2]);
        Bitmap mini = Bitmap.createScaledBitmap(cara, lado, lado, true);
        // Una copia propia: así el frame completo se libera aunque el recorte lo cubra entero.
        return mini == frame ? frame.copy(Bitmap.Config.RGB_565, false) : mini;
    }
}
