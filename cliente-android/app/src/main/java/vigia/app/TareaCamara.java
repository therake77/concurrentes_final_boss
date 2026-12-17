package vigia.app;

import android.Manifest;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.display.DisplayManager;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Display;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import vigia.nucleo.Nv21;
import vigia.nucleo.ServidorCamara;
import vigia.nucleo.UltimoFrame;

/**
 * El celular como cámara IP del sistema (arquitectura.md §1, D-28): captura con Camera2, endereza, comprime a JPEG y
 * sirve {@code /video} (MJPEG) y {@code /shot.jpg} con {@link ServidorCamara}, como {@code camara-web-cpp}. MainServer
 * la lee con la URL en un {@code CAMERA_ADD}. Funciona con la app al frente; no hay servicio en primer plano.
 *
 * <p>Un <i>servicio</i> va de «Iniciar» a «Detener»: un hilo de captura, el servidor HTTP y la cámara abierta. Cambiar
 * de cámara lo reutiliza; cambiar de puerto crea otro.
 *
 * <p><b>Al detener</b> (el usuario, o la app se cierra): se cierran la cámara y el servidor, y {@link UltimoFrame}
 * queda sin frame. Los lectores de MainServer pierden la conexión y reintentan con su espera creciente (D-26).
 * <b>Si Android corta la cámara</b> (otra app la toma, la app pasa a segundo plano, un error del dispositivo): la
 * cámara se cierra y {@link UltimoFrame} queda sin frame con el motivo, pero el servidor <i>sigue escuchando</i>:
 * {@code /shot.jpg} responde 503 y {@code /video} espera, así los lectores no tienen que reconectarse si la cámara
 * vuelve pronto. La actividad la reabre en {@code onStart}; también hay un botón para reabrirla.
 *
 * <p><b>Hilos:</b> {@code camara-captura} ({@link HandlerThread}, uno por servicio): arranca y cierra el servidor,
 * abre y cierra la cámara, recibe todos los callbacks de Camera2 y del {@link ImageReader}, y convierte, gira,
 * comprime y publica cada frame. Al detener termina con {@code quitSafely} después de cerrar todo (si una apertura de
 * la cámara aún no respondió, espera su respuesta, hasta 5 s, para cerrar ese dispositivo); el servicio siguiente
 * espera a que el anterior termine antes de abrir el puerto y la cámara. {@code camara-http} y
 * {@code camara-cliente-<n>} son de {@link ServidorCamara}.
 *
 * <p><b>Candados:</b> el monitor de la instancia protege lo que lee la interfaz (el servicio vigente, la cámara
 * elegida, la fase, el error, las URLs, la resolución y los instantes de los últimos frames). Se toma solo para leer o
 * escribir esos campos: nunca mientras se llama a Camera2, al servidor o a {@link UltimoFrame}, ni al comprimir. Los
 * objetos de Camera2, el lector y los búferes de imagen son de {@code camara-captura} y solo ese hilo los toca (sin
 * candado). {@link Servicio#servidor} es {@code volatile}: lo escribe {@code camara-captura} y la interfaz lee sus
 * clientes. {@link UltimoFrame} y {@link ServidorCamara} tienen sus propios candados.
 */
final class TareaCamara {
    /** D-14: 640×480 o menos. */
    static final int ANCHO_MAX = 640;
    static final int ALTO_MAX = 480;
    static final int CALIDAD_JPEG = 80;
    /** Unos 10 frames por segundo: MainServer muestrea de 2 a 5 (D-14); más solo gasta batería y red. */
    static final long INTERVALO_NS = 100_000_000L;
    static final int PUERTO_MIN = 1024;
    static final int PUERTO_MAX = 65535;

    private static final String PREF_PUERTO = "camaraPuerto";
    private static final String PREF_FRONTAL = "camaraFrontal";
    private static final int MUESTRAS_FPS = 20;
    /** Al volver a la app, lo que se espera a que la otra app suelte la cámara antes de reabrirla. */
    private static final long ESPERA_REABRIR_MS = 300;
    /** Al detener con una apertura en curso: lo más que se espera su respuesta para cerrar el dispositivo. */
    private static final long ESPERA_APERTURA_MS = 5000;

    /** Copia de lo que muestra la interfaz; inmutable. */
    static final class Estado {
        /** El usuario la inició y no la detuvo (aunque Android haya cortado la cámara). */
        final boolean activa;
        final boolean frontal;
        final int puerto;
        final boolean escuchando;
        final boolean capturando;
        /** Android cortó la cámara o no se pudo abrir; el servidor sigue escuchando. */
        final boolean perdida;
        final String fase;
        /** El último problema, o {@code null}. */
        final String error;
        final List<String> urlsVideo;
        final List<String> urlsFoto;
        /** Medidas de los frames que se publican (ya girados), o 0. */
        final int ancho;
        final int alto;
        final double fps;
        final int clientes;
        final long frames;

        Estado(boolean activa, boolean frontal, int puerto, boolean escuchando, boolean capturando, boolean perdida,
                String fase, String error, List<String> urlsVideo, List<String> urlsFoto, int ancho, int alto,
                double fps, int clientes, long frames) {
            this.activa = activa;
            this.frontal = frontal;
            this.puerto = puerto;
            this.escuchando = escuchando;
            this.capturando = capturando;
            this.perdida = perdida;
            this.fase = fase;
            this.error = error;
            this.urlsVideo = urlsVideo;
            this.urlsFoto = urlsFoto;
            this.ancho = ancho;
            this.alto = alto;
            this.fps = fps;
            this.clientes = clientes;
            this.frames = frames;
        }
    }

    private final AplicacionVigia app;
    private final SharedPreferences preferencias;
    private final UltimoFrame ultimo = new UltimoFrame();

    // ---- protegido por this
    /** El servicio en marcha, o {@code null}. */
    private Servicio servicio;
    /** El hilo del último servicio creado: el siguiente espera a que termine. */
    private HandlerThread hiloPrevio;
    private boolean frontal;
    private boolean escuchando;
    private boolean capturando;
    private boolean perdida;
    private String fase = "Cámara detenida.";
    private String error;
    private List<String> urlsVideo = Collections.emptyList();
    private List<String> urlsFoto = Collections.emptyList();
    private int ancho;
    private int alto;
    private final long[] tiempos = new long[MUESTRAS_FPS];
    private int cuenta;

    TareaCamara(AplicacionVigia app, SharedPreferences preferencias) {
        this.app = app;
        this.preferencias = preferencias;
        frontal = preferencias.getBoolean(PREF_FRONTAL, false);
    }

    UltimoFrame ultimo() {
        return ultimo;
    }

    int puerto() {
        return preferencias.getInt(PREF_PUERTO, ServidorCamara.PUERTO_POR_OMISION);
    }

    void guardarPuerto(int puerto) {
        if (puerto < PUERTO_MIN || puerto > PUERTO_MAX) throw new IllegalArgumentException("puerto fuera de rango");
        preferencias.edit().putInt(PREF_PUERTO, puerto).apply();
    }

    synchronized boolean activa() {
        return servicio != null;
    }

    // ------------------------------------------------------------ hilo de la interfaz

    /**
     * Elige la cámara trasera o la frontal y la guarda. Si está sirviendo, cambia de cámara sin cerrar el servidor: los
     * lectores siguen conectados.
     */
    void elegir(boolean frontal) {
        preferencias.edit().putBoolean(PREF_FRONTAL, frontal).apply();
        Servicio s;
        synchronized (this) {
            if (this.frontal == frontal) return;
            this.frontal = frontal;
            s = servicio;
            if (s != null) abriendo();
        }
        if (s != null) s.handler.post(() -> s.abrirCamara(frontal));
    }

    /**
     * Inicia el servicio con el puerto y la cámara guardados; si ya sirve en ese puerto, solo (re)abre la cámara. Con
     * el permiso de cámara ya concedido.
     */
    void iniciar() {
        int puerto = puerto();
        Servicio vigente;
        boolean fr;
        synchronized (this) {
            vigente = servicio;
            fr = frontal;
            if (vigente != null && vigente.puerto == puerto) abriendo();
        }
        if (vigente != null && vigente.puerto == puerto) {
            vigente.handler.post(() -> vigente.abrirCamara(fr));
            return;
        }
        if (vigente != null) vigente.terminar("cambió el puerto");
        Servicio nuevo = new Servicio(puerto);
        HandlerThread previo;
        synchronized (this) {
            previo = hiloPrevio;
            hiloPrevio = nuevo.hilo;
            servicio = nuevo;
            escuchando = false;
            capturando = false;
            perdida = false;
            error = null;
            fase = "Preparando la transmisión…";
            urlsVideo = urlsFoto = Collections.emptyList();
            reiniciarMedidas();
        }
        nuevo.arrancar(previo, fr);
    }

    /** Cierra la cámara y el servidor. */
    void detener(String motivo) {
        Servicio s;
        synchronized (this) {
            s = servicio;
            servicio = null;
            escuchando = false;
            capturando = false;
            perdida = false;
            error = null;
            fase = "Cámara detenida.";
            urlsVideo = urlsFoto = Collections.emptyList();
            reiniciarMedidas();
        }
        if (s != null) s.terminar(motivo);
    }

    /** Al volver a la app: si estaba sirviendo y Android cortó la cámara, la reabre. */
    void reabrirSiSeCorto() {
        Servicio s;
        boolean fr;
        synchronized (this) {
            s = servicio;
            fr = frontal;
            if (s == null || !perdida) return;
            abriendo();
        }
        s.handler.postDelayed(() -> s.abrirCamara(fr), ESPERA_REABRIR_MS);
    }

    Estado estado() {
        Servicio s;
        boolean fr;
        boolean esc;
        boolean cap;
        boolean per;
        String fa;
        String err;
        List<String> video;
        List<String> foto;
        int an;
        int al;
        double fps = 0;
        synchronized (this) {
            s = servicio;
            fr = frontal;
            esc = escuchando;
            cap = capturando;
            per = perdida;
            fa = fase;
            err = error;
            video = urlsVideo;
            foto = urlsFoto;
            an = ancho;
            al = alto;
            int n = Math.min(cuenta, tiempos.length);
            if (n >= 2) {
                long ultimoT = tiempos[(cuenta - 1) % tiempos.length];
                long primero = tiempos[(cuenta - n) % tiempos.length];
                // Sin frames en los últimos 2 s no hay frecuencia que mostrar.
                if (System.nanoTime() - ultimoT < 2_000_000_000L && ultimoT > primero) {
                    fps = (n - 1) * 1e9 / (ultimoT - primero);
                }
            }
        }
        // Fuera del candado: las preferencias, el servidor y el frame tienen los suyos.
        ServidorCamara servidor = s == null ? null : s.servidor;
        return new Estado(s != null, fr, s == null ? puerto() : s.puerto, esc, cap, per, fa, err, video, foto, an, al,
                fps, servidor == null ? 0 : servidor.clientes(), ultimo.numero());
    }

    // ------------------------------------------------------------ avisos de camara-captura (con el candado)

    /** Con el candado tomado. */
    private void abriendo() {
        capturando = false;
        perdida = false;
        error = null;
        fase = "Encendiendo la cámara…";
        reiniciarMedidas();
    }

    /** Con el candado tomado. */
    private void reiniciarMedidas() {
        ancho = alto = 0;
        cuenta = 0;
    }

    /** El servidor escucha y se va a abrir la cámara. */
    private synchronized void escuchandoEn(Servicio s, List<String> video, List<String> foto) {
        if (servicio != s) return;
        abriendo();
        escuchando = true;
        urlsVideo = Collections.unmodifiableList(video);
        urlsFoto = Collections.unmodifiableList(foto);
    }

    private synchronized void falloServidor(Servicio s, String motivo) {
        if (servicio != s) return;
        servicio = null;
        escuchando = false;
        capturando = false;
        perdida = false;
        error = motivo;
        fase = "Cámara detenida.";
    }

    private synchronized void enMarcha(Servicio s) {
        if (servicio != s) return;
        capturando = true;
        perdida = false;
        error = null;
        fase = "Transmitiendo con la cámara " + (frontal ? "frontal." : "trasera.");
    }

    private synchronized void cortada(Servicio s, String motivo) {
        if (servicio != s) return;
        capturando = false;
        perdida = true;
        error = motivo;
        fase = "Sin imagen: se cortó la cámara. Las direcciones siguen activas.";
        reiniciarMedidas();
    }

    private synchronized void publicado(Servicio s, int an, int al) {
        if (servicio != s) return;
        ancho = an;
        alto = al;
        tiempos[cuenta % tiempos.length] = System.nanoTime();
        // Solo importan las últimas muestras: así no se desborda.
        cuenta = cuenta + 1 < 2 * tiempos.length ? cuenta + 1 : tiempos.length + (cuenta + 1) % tiempos.length;
    }

    private synchronized void problema(Servicio s, String motivo) {
        if (servicio == s) error = motivo;
    }

    // ------------------------------------------------------------ un servicio: de Iniciar a Detener

    private final class Servicio {
        final int puerto;
        final HandlerThread hilo = new HandlerThread("camara-captura");
        final Handler handler;
        /** Lo escribe {@code camara-captura}; la interfaz lee sus clientes. */
        volatile ServidorCamara servidor;

        // ---- solo camara-captura
        private final Display pantalla;
        private Camara camara;
        /** Aperturas pedidas a Camera2 que aún no respondieron (ni onOpened, ni onDisconnected, ni onError). */
        private int pendientes;
        private boolean terminando;
        private byte[] nv21;
        private byte[] girado;
        private final ByteArrayOutputStream salida = new ByteArrayOutputStream(64 * 1024);

        Servicio(int puerto) {
            this.puerto = puerto;
            hilo.start();
            handler = new Handler(hilo.getLooper());
            // DisplayManager sirve desde el contexto de la aplicación; getRotation() se puede leer desde cualquier hilo.
            pantalla = app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        }

        /** Hilo de la interfaz. */
        void arrancar(HandlerThread previo, boolean frontal) {
            handler.post(() -> {
                esperar(previo);
                ServidorCamara s = new ServidorCamara(ultimo);
                try {
                    s.iniciar(puerto);
                } catch (IOException | RuntimeException e) {
                    s.close();
                    falloServidor(this, e.getMessage() != null ? e.getMessage() : "No se pudo abrir el puerto " + puerto);
                    hilo.quitSafely();
                    return;
                }
                servidor = s;
                abrirCamara(frontal);
            });
        }

        /**
         * Hilo de la interfaz: cierra todo en {@code camara-captura} y termina ese hilo. Si una apertura aún no respondió,
         * el hilo sigue vivo hasta que responda, para cerrar ese dispositivo (si no, quedaría abierto sin dueño).
         */
        void terminar(String motivo) {
            handler.post(() -> {
                terminando = true;
                cerrarCamara();
                ultimo.limpiar("cámara detenida: " + motivo);
                ServidorCamara s = servidor;
                servidor = null;
                if (s != null) s.close();
                if (pendientes == 0) hilo.quitSafely();
                else handler.postDelayed(hilo::quitSafely, ESPERA_APERTURA_MS);
            });
        }

        // ---- camara-captura

        private void esperar(HandlerThread previo) {
            if (previo == null) return;
            try {
                previo.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        void abrirCamara(boolean frontal) {
            cerrarCamara();
            if (servidor == null) return; // ya se detuvo
            ultimo.limpiar("abriendo la cámara");
            // Las direcciones se vuelven a mirar cada vez: la red WiFi pudo cambiar.
            escuchandoEn(this, ServidorCamara.urls(puerto, "/video"), ServidorCamara.urls(puerto, "/shot.jpg"));
            camara = new Camara(frontal);
            camara.abrir();
        }

        private void cerrarCamara() {
            if (camara != null) camara.cerrar();
            camara = null;
        }

        /** Convierte la imagen a NV21, la endereza, la comprime y la publica. */
        private void publicar(Image imagen, int orientacionSensor, boolean frontal) {
            int w = imagen.getWidth();
            int h = imagen.getHeight();
            Image.Plane[] p = imagen.getPlanes();
            nv21 = Nv21.desdePlanos(w, h, p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride(),
                    p[1].getBuffer(), p[1].getRowStride(), p[1].getPixelStride(), p[2].getBuffer(),
                    p[2].getRowStride(), p[2].getPixelStride(), nv21);
            // Surface.ROTATION_0..ROTATION_270 valen 0..3.
            int rotacion = pantalla == null ? 0 : 90 * pantalla.getRotation();
            int giro = Nv21.giro(orientacionSensor, rotacion, frontal);
            byte[] derecha = nv21;
            if (giro != 0) {
                girado = Nv21.girar(nv21, w, h, giro, girado);
                derecha = girado;
            }
            int an = giro % 180 == 0 ? w : h;
            int al = giro % 180 == 0 ? h : w;
            salida.reset();
            YuvImage yuv = new YuvImage(derecha, ImageFormat.NV21, an, al, null);
            if (!yuv.compressToJpeg(new Rect(0, 0, an, al), CALIDAD_JPEG, salida)) {
                throw new IllegalStateException("YuvImage no pudo comprimir el frame");
            }
            // Un arreglo nuevo por frame: UltimoFrame lo toma sin copiarlo.
            ultimo.publicar(salida.toByteArray());
            publicado(this, an, al);
        }

        /**
         * Una apertura de una cámara: dispositivo, sesión de captura con un solo destino y el lector. Todo en
         * {@code camara-captura}. Al cerrarla, los callbacks que aún lleguen de ella se ignoran.
         */
        private final class Camara {
            final boolean frontal;
            boolean cerrada;
            CameraDevice dispositivo;
            CameraCaptureSession sesion;
            ImageReader lector;
            int orientacionSensor;
            long siguienteNs;
            /** Se pidió openCamera y aún no hubo respuesta. */
            boolean pendiente;

            Camara(boolean frontal) {
                this.frontal = frontal;
            }

            void abrir() {
                CameraManager cm = app.getSystemService(CameraManager.class);
                try {
                    if (app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        fallo("Falta el permiso de cámara.");
                        return;
                    }
                    String id = buscar(cm);
                    if (id == null) {
                        fallo("Este celular no tiene cámara " + (frontal ? "frontal." : "trasera."));
                        return;
                    }
                    CameraCharacteristics c = cm.getCameraCharacteristics(id);
                    Integer o = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    orientacionSensor = o == null ? 0 : o;
                    StreamConfigurationMap mapa = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    Size[] tamanos = mapa == null ? null : mapa.getOutputSizes(ImageFormat.YUV_420_888);
                    if (tamanos == null || tamanos.length == 0) {
                        fallo("La cámara no entrega imágenes YUV.");
                        return;
                    }
                    int[] anchos = new int[tamanos.length];
                    int[] altos = new int[tamanos.length];
                    for (int i = 0; i < tamanos.length; i++) {
                        anchos[i] = tamanos[i].getWidth();
                        altos[i] = tamanos[i].getHeight();
                    }
                    int k = Nv21.tamano(anchos, altos, ANCHO_MAX, ALTO_MAX);
                    // 2 imágenes bastan para acquireLatestImage; la tercera da margen mientras se comprime.
                    lector = ImageReader.newInstance(anchos[k], altos[k], ImageFormat.YUV_420_888, 3);
                    lector.setOnImageAvailableListener(this::llego, handler);
                    pendiente = true;
                    pendientes++;
                    cm.openCamera(id, alAbrir, handler);
                } catch (CameraAccessException e) {
                    respondio(); // si openCamera lanzó, no habrá callback
                    fallo("No se pudo abrir la cámara: " + motivo(e));
                } catch (SecurityException e) {
                    respondio();
                    fallo("Falta el permiso de cámara.");
                } catch (RuntimeException e) {
                    respondio();
                    fallo("No se pudo abrir la cámara: " + e);
                }
            }

            /** La apertura respondió: si se estaba deteniendo y era la última, ya puede terminar el hilo. */
            private void respondio() {
                if (!pendiente) return;
                pendiente = false;
                pendientes--;
                if (terminando && pendientes == 0) hilo.quitSafely();
            }

            private String buscar(CameraManager cm) throws CameraAccessException {
                int lado = frontal ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
                for (String id : cm.getCameraIdList()) {
                    Integer l = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                    if (l != null && l == lado) return id;
                }
                return null;
            }

            private final CameraDevice.StateCallback alAbrir = new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice d) {
                    if (cerrada) {
                        // Se cerró (se cambió de cámara o se detuvo) mientras abría.
                        d.close();
                        respondio();
                        return;
                    }
                    respondio();
                    dispositivo = d;
                    try {
                        crearSesion(d);
                    } catch (CameraAccessException e) {
                        fallo("No se pudo preparar la captura: " + motivo(e));
                    } catch (RuntimeException e) {
                        fallo("No se pudo preparar la captura: " + e);
                    }
                }

                @Override
                public void onDisconnected(CameraDevice d) {
                    // También llega en lugar de onOpened si no se pudo abrir.
                    d.close();
                    respondio();
                    if (!cerrada) fallo("Android le quitó la cámara a la app (otra app la tomó o la app pasó a "
                            + "segundo plano).");
                }

                @Override
                public void onError(CameraDevice d, int codigo) {
                    d.close();
                    respondio();
                    if (!cerrada) fallo(textoError(codigo));
                }
            };

            @SuppressWarnings("deprecation") // la forma con SessionConfiguration pide API 28 y minSdk es 26
            private void crearSesion(CameraDevice d) throws CameraAccessException {
                d.createCaptureSession(Collections.singletonList(lector.getSurface()), alConfigurar, handler);
            }

            private final CameraCaptureSession.StateCallback alConfigurar = new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (cerrada) {
                        s.close();
                        return;
                    }
                    sesion = s;
                    try {
                        CaptureRequest.Builder b = dispositivo.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        b.addTarget(lector.getSurface());
                        s.setRepeatingRequest(b.build(), null, handler);
                    } catch (CameraAccessException e) {
                        fallo("No se pudo empezar a capturar: " + motivo(e));
                        return;
                    } catch (RuntimeException e) {
                        fallo("No se pudo empezar a capturar: " + e);
                        return;
                    }
                    ultimo.estado("capturando");
                    enMarcha(Servicio.this);
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession s) {
                    if (!cerrada) fallo("La cámara no aceptó la captura a " + lector.getWidth() + "×"
                            + lector.getHeight() + ".");
                }
            };

            /** Llega una imagen (unas 30 por segundo): se publica una cada {@link #INTERVALO_NS} y las demás se sueltan. */
            private void llego(ImageReader r) {
                if (cerrada) return;
                Image im;
                try {
                    im = r.acquireLatestImage();
                } catch (IllegalStateException e) {
                    return;
                }
                if (im == null) return;
                try {
                    long ahora = System.nanoTime();
                    if (ahora < siguienteNs) return;
                    // Sin acumular atraso: tras una pausa no salen varios seguidos.
                    siguienteNs = Math.max(siguienteNs + INTERVALO_NS, ahora + INTERVALO_NS / 2);
                    publicar(im, orientacionSensor, frontal);
                } catch (RuntimeException e) {
                    // Ese frame se salta; el siguiente puede salir bien.
                    problema(Servicio.this, "Se descartó un frame: " + e);
                } finally {
                    im.close();
                }
            }

            /** Cierra en orden: sesión, dispositivo y lector. Idempotente. */
            void cerrar() {
                if (cerrada) return;
                cerrada = true;
                if (sesion != null) {
                    try {
                        sesion.close();
                    } catch (RuntimeException e) {
                        // el dispositivo ya estaba cerrado
                    }
                    sesion = null;
                }
                if (dispositivo != null) dispositivo.close();
                dispositivo = null;
                if (lector != null) {
                    lector.setOnImageAvailableListener(null, null);
                    lector.close();
                }
                lector = null;
            }

            /** La cámara no sirve: se cierra, se avisa y el servidor sigue escuchando sin frame. */
            private void fallo(String motivo) {
                cerrar();
                ultimo.limpiar("sin cámara: " + motivo);
                cortada(Servicio.this, motivo);
            }
        }
    }

    private static String motivo(CameraAccessException e) {
        switch (e.getReason()) {
            case CameraAccessException.CAMERA_DISABLED: return "la cámara está deshabilitada en este celular";
            case CameraAccessException.CAMERA_DISCONNECTED: return "la cámara se desconectó";
            case CameraAccessException.CAMERA_IN_USE: return "otra app está usando la cámara";
            case CameraAccessException.MAX_CAMERAS_IN_USE: return "hay demasiadas cámaras abiertas";
            default: return String.valueOf(e.getMessage());
        }
    }

    private static String textoError(int codigo) {
        switch (codigo) {
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE: return "Otra app está usando la cámara.";
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE: return "Hay demasiadas cámaras abiertas.";
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED:
                return "Android no deja usar la cámara ahora (¿la app pasó a segundo plano?).";
            case CameraDevice.StateCallback.ERROR_CAMERA_DEVICE: return "La cámara tuvo un error y se cerró.";
            case CameraDevice.StateCallback.ERROR_CAMERA_SERVICE: return "El servicio de cámara de Android falló.";
            default: return "Error de cámara " + codigo + ".";
        }
    }
}
