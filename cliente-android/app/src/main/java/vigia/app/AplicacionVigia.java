package vigia.app;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.List;
import vigia.nucleo.CargadorFrames;
import vigia.nucleo.Claves;
import vigia.nucleo.Direccion;
import vigia.nucleo.ModeloVigilante;
import vigia.nucleo.Plazos;
import vigia.nucleo.SesionVigilante;

/**
 * Lo que vive tanto como el proceso: direcciones guardadas, claves de idempotencia, la sesión del vigilante, las
 * descargas de frames, las tareas de registros y alta, y la cámara IP. Así nada se pierde al cambiar de pestaña o si
 * Android recrea la actividad.
 *
 * <p><b>Hilos de la app.</b> El de la interfaz solo dibuja y lee copias del estado 4 veces por segundo; nunca toca la
 * red. Los demás: {@code vigia-sesion} y {@code vigia-reloj} (sesión del vigilante), {@code frames-0/1} (descargas),
 * {@code miniaturas} y {@code ampliado} (decodificar y recortar), {@code registros} ({@code SUBMIT}), {@code alta}
 * (preparar fotos y {@code ENROLL}) y, mientras el celular sirve su cámara ({@link TareaCamara}),
 * {@code camara-captura} (Camera2: abrir, recibir, girar y comprimir cada frame), {@code camara-http} (acepta
 * conexiones) y un {@code camara-cliente-<n>} por cada conexión a {@code /video} o {@code /shot.jpg}. Cada clase
 * documenta qué protege su candado.
 *
 * <p>Los campos de esta clase solo se tocan desde el hilo de la interfaz.
 */
public final class AplicacionVigia extends Application {
    private static final String PREFERENCIAS = "vigia";

    final Plazos plazos = new Plazos();
    final ModeloVigilante modelo = new ModeloVigilante();
    Claves claves;
    Miniaturas miniaturas;
    TareaRegistros registros;
    TareaAlta alta;
    TareaCamara camara;

    private SharedPreferences preferencias;
    private SesionVigilante sesion;
    private CargadorFrames cargador;
    private List<Direccion> instancias;

    @Override
    public void onCreate() {
        super.onCreate();
        preferencias = getSharedPreferences(PREFERENCIAS, MODE_PRIVATE);
        String id = preferencias.getString("idCliente", null);
        if (id == null) {
            id = Claves.nuevoIdCliente();
            preferencias.edit().putString("idCliente", id).apply();
        }
        claves = new Claves(id, System.currentTimeMillis());
        try {
            instancias = Direccion.parsear(textoDirecciones());
        } catch (IllegalArgumentException e) {
            instancias = Direccion.parsear(Direccion.RED_LABORATORIO);
        }
        miniaturas = new Miniaturas(new Handler(Looper.getMainLooper()));
        registros = new TareaRegistros(this);
        alta = new TareaAlta(this);
        camara = new TareaCamara(this, preferencias);
        abrirCargador();
    }

    String textoDirecciones() {
        return preferencias.getString("instancias", Direccion.RED_LABORATORIO);
    }

    List<Direccion> instancias() {
        return instancias;
    }

    /** @throws IllegalArgumentException con el motivo si el texto no sirve */
    void guardarDirecciones(String texto) {
        List<Direccion> nuevas = Direccion.parsear(texto);
        preferencias.edit().putString("instancias", texto.trim()).apply();
        instancias = nuevas;
        boolean habia = sesion != null;
        detenerSesion();
        modelo.reiniciar();
        cargador.close();
        abrirCargador();
        if (habia) iniciarSesion();
    }

    private void abrirCargador() {
        cargador = new CargadorFrames(instancias, plazos, 2, 12L * 1024 * 1024, 48);
        miniaturas.usar(cargador);
    }

    CargadorFrames cargador() {
        return cargador;
    }

    /** La sesión en marcha, o {@code null}. */
    SesionVigilante sesion() {
        return sesion;
    }

    void iniciarSesion() {
        if (sesion != null) return;
        CargadorFrames deEstaSesion = cargador;
        sesion = new SesionVigilante(instancias, claves.idCliente, modelo, plazos, new SesionVigilante.Escucha() {
            @Override
            public void estado(SesionVigilante.Estado e) {
                // Los frames se piden a la instancia que se sabe que responde.
                if (e.conectado) deEstaSesion.preferir(e.instancia);
            }
        });
        sesion.iniciar();
    }

    void detenerSesion() {
        if (sesion != null) sesion.close();
        sesion = null;
    }
}
