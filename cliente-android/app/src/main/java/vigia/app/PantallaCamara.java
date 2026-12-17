package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Locale;
import vigia.nucleo.ServidorCamara;
import vigia.nucleo.UltimoFrame;

/**
 * El celular como cámara IP (D-28): iniciar y detener, trasera o frontal, el puerto, las URLs para el
 * {@code CAMERA_ADD}, el estado y una vista previa del último frame publicado, para ver que sale derecho.
 *
 * <p>La vista previa se decodifica en el hilo de la interfaz, pero solo cuando cambió el número de frame y a lo sumo
 * cuatro veces por segundo (en {@link #refrescar}), a la mitad de resolución: unos 320×240 píxeles.
 */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaCamara extends ScrollView implements Pantalla {
    /** Lo que solo puede hacer la actividad. */
    interface Acciones {
        /** Pide el permiso de cámara si falta y, con él, inicia (o reabre) la cámara con lo guardado. */
        void iniciarCamara();
    }

    private final AplicacionVigia app;
    private final Button principal;
    private final Button reabrir;
    private final Button trasera;
    private final Button frontal;
    private final EditText puerto;
    private final TextView fase;
    private final TextView medidas;
    private final TextView error;
    private final TextView urls;
    private final ImageView vista;
    private final TextView sinImagen;
    private long visto = -1;
    /** Lo último que se pintó en los botones: solo se vuelven a pintar si cambia. */
    private String botones = "";

    PantallaCamara(Context c, AplicacionVigia app, Acciones acciones) {
        super(c);
        this.app = app;
        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, 16);
        col.setPadding(m, m, m, m);

        col.addView(Tema.titulo(c, "Cámara IP"));
        col.addView(Tema.texto(c, "Este celular sirve su cámara por HTTP, como la cámara web de una laptop. "
                + "MainServer la lee con una de las URLs de abajo en un CAMERA_ADD; tiene que estar en la misma red. "
                + "Deja la app al frente mientras sirve: si Android corta la cámara, se reabre al volver.", 13,
                Tema.GRIS, false));

        LinearLayout lado = Tema.fila(c);
        trasera = Tema.botonClaro(c, "Trasera");
        frontal = Tema.botonClaro(c, "Frontal");
        lado.addView(trasera, Tema.parte(c, 0));
        LinearLayout.LayoutParams p = Tema.parte(c, 0);
        p.leftMargin = Tema.dp(c, 8);
        lado.addView(frontal, p);
        col.addView(lado, Tema.ancho(c, 12));

        LinearLayout filaPuerto = Tema.fila(c);
        filaPuerto.setGravity(Gravity.CENTER_VERTICAL);
        filaPuerto.addView(Tema.texto(c, "Puerto", 16, Tema.TEXTO, false));
        puerto = Tema.campo(c, String.valueOf(ServidorCamara.PUERTO_POR_OMISION), InputType.TYPE_CLASS_NUMBER);
        puerto.setText(String.valueOf(app.camara.puerto()));
        puerto.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(Tema.dp(c, 120),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.leftMargin = Tema.dp(c, 12);
        filaPuerto.addView(puerto, pp);
        col.addView(filaPuerto, Tema.ancho(c, 4));

        principal = Tema.botonVerde(c, "Iniciar cámara IP");
        col.addView(principal, Tema.ancho(c, 8));
        reabrir = Tema.botonClaro(c, "Reabrir la cámara");
        reabrir.setVisibility(GONE);
        col.addView(reabrir, Tema.ancho(c, 8));

        fase = Tema.texto(c, "", 16, Tema.TEXTO, true);
        col.addView(fase, Tema.ancho(c, 12));
        medidas = Tema.texto(c, "", 13, Tema.GRIS, false);
        col.addView(medidas, Tema.ancho(c, 2));
        error = Tema.texto(c, "", 13, Tema.ROJO, false);
        col.addView(error, Tema.ancho(c, 2));
        urls = Tema.texto(c, "", 14, Tema.TEXTO, false);
        urls.setTypeface(Typeface.MONOSPACE);
        urls.setTextIsSelectable(true);
        col.addView(urls, Tema.ancho(c, 8));

        FrameLayout marco = new FrameLayout(c);
        marco.setBackgroundColor(Color.BLACK);
        vista = new ImageView(c);
        vista.setScaleType(ImageView.ScaleType.FIT_CENTER);
        vista.setContentDescription("Último frame que sirve la cámara");
        marco.addView(vista, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        sinImagen = Tema.texto(c, "Sin imagen", 15, 0xFFB0B8C4, false);
        marco.addView(sinImagen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        LinearLayout.LayoutParams pm = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Tema.dp(c, 280));
        pm.topMargin = Tema.dp(c, 12);
        col.addView(marco, pm);
        addView(col);

        trasera.setOnClickListener(v -> {
            app.camara.elegir(false);
            refrescar();
        });
        frontal.setOnClickListener(v -> {
            app.camara.elegir(true);
            refrescar();
        });
        principal.setOnClickListener(v -> {
            if (app.camara.activa()) {
                app.camara.detener("la detuvo el usuario");
            } else {
                int n = leerPuerto();
                if (n < 0) {
                    Toast.makeText(c, "Puerto inválido: de " + TareaCamara.PUERTO_MIN + " a " + TareaCamara.PUERTO_MAX
                            + ".", Toast.LENGTH_LONG).show();
                    return;
                }
                app.camara.guardarPuerto(n);
                acciones.iniciarCamara();
            }
            refrescar();
        });
        reabrir.setOnClickListener(v -> {
            acciones.iniciarCamara();
            refrescar();
        });
        refrescar();
    }

    private int leerPuerto() {
        try {
            int n = Integer.parseInt(puerto.getText().toString().trim());
            return n >= TareaCamara.PUERTO_MIN && n <= TareaCamara.PUERTO_MAX ? n : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @Override
    public void refrescar() {
        TareaCamara.Estado e = app.camara.estado();
        String firma = e.activa + " " + e.frontal + " " + e.perdida;
        if (!firma.equals(botones)) {
            botones = firma;
            Context c = getContext();
            principal.setText(e.activa ? "Detener" : "Iniciar cámara IP");
            principal.setBackground(Tema.fondo(c, e.activa ? Tema.ROJO : Tema.VERDE, 8));
            reabrir.setVisibility(e.activa && e.perdida ? VISIBLE : GONE);
            puerto.setEnabled(!e.activa);
            if (e.activa) puerto.setText(String.valueOf(e.puerto));
            elegida(trasera, !e.frontal);
            elegida(frontal, e.frontal);
        }

        poner(fase, e.fase);
        String m = "";
        if (e.capturando) {
            m = String.format(Locale.getDefault(), "%s · %.1f frames/s · %d %s · %d frames publicados",
                    e.ancho > 0 ? e.ancho + "×" + e.alto : "sin frames aún", e.fps, e.clientes,
                    e.clientes == 1 ? "cliente" : "clientes", e.frames);
        } else if (e.escuchando) {
            m = "Escuchando en el puerto " + e.puerto + " · " + e.clientes + (e.clientes == 1 ? " cliente" : " clientes");
        }
        poner(medidas, m);
        poner(error, e.error == null ? "" : e.error);
        error.setVisibility(e.error == null ? GONE : VISIBLE);
        // Solo cuando cambia: setText borraría lo que el usuario tenga seleccionado para copiar.
        String u = e.escuchando ? "Video (MJPEG):\n" + String.join("\n", e.urlsVideo) + "\n\nFoto (JPEG):\n"
                + String.join("\n", e.urlsFoto) : "";
        poner(urls, u);
        urls.setVisibility(u.isEmpty() ? GONE : VISIBLE);

        UltimoFrame.Frame f = e.activa ? app.camara.ultimo().ultimo() : null;
        if (f == null) {
            if (visto != -1) vista.setImageDrawable(null);
            visto = -1;
            sinImagen.setVisibility(VISIBLE);
        } else if (f.numero != visto) {
            visto = f.numero;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.length, o);
            if (b != null) {
                vista.setImageBitmap(b);
                sinImagen.setVisibility(GONE);
            }
        }
    }

    private void elegida(Button b, boolean si) {
        Context c = getContext();
        b.setBackground(Tema.fondo(c, si ? Tema.AZUL : Tema.AZUL_CLARO, 8));
        b.setTextColor(si ? Color.WHITE : Tema.AZUL_OSCURO);
        b.setTypeface(si ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private static void poner(TextView v, String t) {
        if (!t.contentEquals(v.getText())) v.setText(t);
    }

    @Override
    protected void onDetachedFromWindow() {
        // Al cambiar de pestaña: la próxima vez se vuelve a decodificar el frame vigente.
        visto = -1;
        vista.setImageDrawable(null);
        sinImagen.setVisibility(VISIBLE);
        super.onDetachedFromWindow();
    }
}
