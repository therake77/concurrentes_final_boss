package vigia.app;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import vigia.nucleo.ServidorCamara;
import vigia.nucleo.UltimoFrame;

/**
 * El celular como cámara IP (D-28): iniciar y detener, trasera o frontal, el puerto, las URLs para el
 * {@code CAMERA_ADD} («Agregar cámara»), el estado y una vista previa del último frame publicado, para ver que sale
 * derecho.
 *
 * <p>La vista previa se decodifica en el hilo de la interfaz, pero solo cuando cambió el número de frame y a lo sumo
 * cuatro veces por segundo (en {@link #refrescar}), a la mitad de resolución: unos 320×240 píxeles. Todo corre en el
 * hilo de la interfaz; no hay candados.
 */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaCamara extends LinearLayout implements Pantalla {
    /** Lo que solo puede hacer la actividad. */
    interface Acciones {
        /** Pide el permiso de cámara si falta y, con él, inicia (o reabre) la cámara con lo guardado. */
        void iniciarCamara();
    }

    private final AplicacionVigia app;
    private final Button iniciar;
    private final Button detener;
    private final Button reabrir;
    private final Tema.Segmentado lente;
    private final EditText puerto;
    private final Marco marco;
    private final ImageView vista;
    private final TextView sinImagen;
    private final TextView enVivo;
    private final LinearLayout direcciones;
    private final TextView resolucion;
    private final TextView fps;
    private final TextView clientes;
    private final TextView frames;
    private final TextView fase;
    private final TextView error;
    private long visto = -1;
    /** Lo último que se pintó en los botones y el marco: solo se vuelven a pintar si cambia. */
    private String botones = "";
    /** Las URLs que se pintaron: las filas se rehacen solo si cambian (rehacerlas borraría una selección). */
    private String urls;

    PantallaCamara(Context c, AplicacionVigia app, Acciones acciones) {
        super(c);
        this.app = app;
        setOrientation(VERTICAL);
        addView(Tema.cabecera(c, "Cámara"), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView desliza = new ScrollView(c);
        addView(desliza, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, Tema.ESP_L);
        col.setPadding(m, m, m, m);
        desliza.addView(col);

        // Vista previa en 4:3: negra mientras sirve, gris claro con «Cámara detenida» si no.
        marco = new Marco(c);
        vista = new ImageView(c);
        vista.setScaleType(ImageView.ScaleType.FIT_CENTER);
        vista.setContentDescription("Último frame que sirve la cámara");
        marco.addView(vista, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        sinImagen = Tema.texto(c, "Cámara detenida", Tema.Estilo.CUERPO_MD, Tema.GRIS);
        sinImagen.setGravity(Gravity.CENTER);
        marco.addView(sinImagen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        enVivo = Tema.insignia(c, "● EN VIVO", Tema.ROJO, Tema.BLANCO);
        Tema.negrita(enVivo, true);
        enVivo.setVisibility(GONE);
        FrameLayout.LayoutParams pv = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        pv.leftMargin = pv.topMargin = Tema.dp(c, Tema.ESP_S);
        marco.addView(enVivo, pv);
        col.addView(marco, Tema.ancho(c, 0));

        // Lente (7/12) y puerto (5/12), alineados abajo.
        LinearLayout opciones = Tema.fila(c);
        opciones.setBaselineAligned(false);
        opciones.setGravity(Gravity.BOTTOM);
        LinearLayout colLente = Tema.columna(c);
        colLente.addView(Tema.etiquetaCampo(c, "Lente"));
        lente = Tema.segmentado(c, "Trasera", "Frontal");
        lente.setContentDescription("Lente de la cámara");
        colLente.addView(lente, Tema.ancho(c, 0));
        opciones.addView(colLente, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 7));
        LinearLayout colPuerto = Tema.columna(c);
        colPuerto.addView(Tema.etiquetaCampo(c, "Puerto"));
        puerto = Tema.campoMono(c, String.valueOf(ServidorCamara.PUERTO_POR_OMISION), InputType.TYPE_CLASS_NUMBER);
        puerto.setSingleLine(true);
        puerto.setGravity(Gravity.CENTER_VERTICAL);
        // Al alto del selector, para que las dos etiquetas queden en la misma línea.
        puerto.setMinHeight(Tema.dp(c, Tema.ALTO_BOTON_SECUNDARIO));
        puerto.setPadding(Tema.dp(c, Tema.ESP_M), 0, Tema.dp(c, Tema.ESP_M), 0);
        puerto.setText(String.valueOf(app.camara.puerto()));
        colPuerto.addView(puerto, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Tema.dp(c, Tema.ALTO_BOTON_SECUNDARIO)));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 5);
        pp.leftMargin = Tema.dp(c, Tema.ESP_S);
        opciones.addView(colPuerto, pp);
        col.addView(opciones, Tema.ancho(c, Tema.ESP_M));

        // Un solo botón a la vista: «Iniciar cámara» (principal) o «Detener» (peligro).
        iniciar = Tema.botonPrincipal(c, "Iniciar cámara");
        col.addView(iniciar, Tema.ancho(c, Tema.ESP_M));
        detener = Tema.botonPeligro(c, "Detener");
        detener.setVisibility(GONE);
        col.addView(detener, Tema.ancho(c, Tema.ESP_M));
        reabrir = Tema.botonSecundario(c, "Reabrir la cámara");
        reabrir.setVisibility(GONE);
        col.addView(reabrir, Tema.ancho(c, Tema.ESP_S));

        // Direcciones para «Agregar cámara».
        LinearLayout tarjeta = Tema.tarjeta(c, Tema.AZUL_CLARO);
        tarjeta.addView(Tema.texto(c, "Direcciones para agregar esta cámara", Tema.Estilo.TITULO_SM,
                Tema.AZUL_OSCURO));
        direcciones = Tema.columna(c);
        tarjeta.addView(direcciones, Tema.ancho(c, Tema.ESP_S));
        col.addView(tarjeta, Tema.ancho(c, Tema.ESP_M));

        // Tres indicadores: resolución, fps y clientes; debajo, los frames publicados.
        LinearLayout indicadores = Tema.fila(c);
        resolucion = indicador(c, indicadores, 0);
        fps = indicador(c, indicadores, Tema.ESP_S);
        clientes = indicador(c, indicadores, Tema.ESP_S);
        col.addView(indicadores, Tema.ancho(c, Tema.ESP_M));
        frames = Tema.texto(c, "", Tema.Estilo.MONO_SM, Tema.GRIS);
        col.addView(frames, Tema.ancho(c, Tema.ESP_XS));

        // Estado: la fase y, si hay, el error en rojo.
        fase = Tema.texto(c, "", Tema.Estilo.TITULO_SM, Tema.TEXTO);
        col.addView(fase, Tema.ancho(c, Tema.ESP_M));
        error = Tema.texto(c, "", Tema.Estilo.CUERPO_SM, Tema.ROJO);
        error.setVisibility(GONE);
        col.addView(error, Tema.ancho(c, Tema.ESP_XS));

        // Nota y, debajo, el detalle técnico en pequeño.
        col.addView(Tema.texto(c, "Deja la app al frente mientras transmite: si Android corta la cámara, se reabre al "
                + "volver a la app. El servidor tiene que estar en la misma red que este celular.",
                Tema.Estilo.CUERPO_SM, Tema.GRIS), Tema.ancho(c, Tema.ESP_M));
        col.addView(Tema.texto(c, "HTTP: /video (MJPEG) y /shot.jpg (JPEG). MainServer la lee con una de estas URLs "
                + "en un CAMERA_ADD.", Tema.Estilo.MONO_SM, Tema.GRIS), Tema.ancho(c, Tema.ESP_XS));

        lente.alCambiar(n -> {
            app.camara.elegir(n == 1);
            refrescar();
        });
        View.OnClickListener alternar = v -> {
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
        };
        iniciar.setOnClickListener(alternar);
        detener.setOnClickListener(alternar);
        reabrir.setOnClickListener(v -> {
            acciones.iniciarCamara();
            refrescar();
        });
        refrescar();
    }

    /** Una caja {@link Tema#GRIS_CLARO} con un valor en mono-sm, a un tercio del ancho. */
    private static TextView indicador(Context c, LinearLayout fila, int margenDp) {
        TextView v = Tema.texto(c, "", Tema.Estilo.MONO_SM, Tema.GRIS);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        v.setBackground(Tema.fondo(c, Tema.GRIS_CLARO, Tema.RADIO, Tema.DIVISOR));
        int r = Tema.dp(c, Tema.ESP_S);
        v.setPadding(r, r, r, r);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        p.leftMargin = Tema.dp(c, margenDp);
        fila.addView(v, p);
        return v;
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
        Context c = getContext();
        String firma = e.activa + " " + e.frontal + " " + e.perdida;
        if (!firma.equals(botones)) {
            botones = firma;
            iniciar.setVisibility(e.activa ? GONE : VISIBLE);
            detener.setVisibility(e.activa ? VISIBLE : GONE);
            reabrir.setVisibility(e.activa && e.perdida ? VISIBLE : GONE);
            puerto.setEnabled(!e.activa);
            if (e.activa) puerto.setText(String.valueOf(e.puerto));
            lente.elegir(e.frontal ? 1 : 0);
            marco.setBackground(Tema.fondo(c, e.activa ? Tema.NEGRO_CAMARA : Tema.GRIS_CLARO, Tema.RADIO,
                    Tema.DIVISOR));
            sinImagen.setText(e.activa ? "Sin imagen" : "Cámara detenida");
            sinImagen.setTextColor(e.activa ? Tema.BORDE : Tema.GRIS);
        }
        enVivo.setVisibility(e.capturando ? VISIBLE : GONE);

        poner(fase, e.fase);
        poner(error, e.error == null ? "" : e.error);
        error.setVisibility(e.error == null ? GONE : VISIBLE);

        int tono = e.capturando ? Tema.TEXTO : Tema.GRIS;
        poner(resolucion, e.ancho > 0 ? e.ancho + "×" + e.alto : "—");
        poner(fps, e.capturando ? String.format(Locale.getDefault(), "%.1f fps", e.fps) : "0 fps");
        poner(clientes, e.clientes + (e.clientes == 1 ? " cliente" : " clientes"));
        resolucion.setTextColor(tono);
        fps.setTextColor(tono);
        clientes.setTextColor(tono);
        String f = e.capturando ? e.frames + " frames publicados"
                : e.escuchando ? "Escuchando en el puerto " + e.puerto : "";
        poner(frames, f);
        frames.setVisibility(f.isEmpty() ? GONE : VISIBLE);

        List<String> video = e.escuchando ? e.urlsVideo : Collections.emptyList();
        List<String> foto = e.escuchando ? e.urlsFoto : Collections.emptyList();
        String u = video + " " + foto;
        if (!u.equals(urls)) {
            urls = u;
            pintarDirecciones(video, foto);
        }

        UltimoFrame.Frame fr = e.activa ? app.camara.ultimo().ultimo() : null;
        if (fr == null) {
            if (visto != -1) vista.setImageDrawable(null);
            visto = -1;
            sinImagen.setVisibility(VISIBLE);
        } else if (fr.numero != visto) {
            visto = fr.numero;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeByteArray(fr.jpeg, 0, fr.jpeg.length, o);
            if (b != null) {
                vista.setImageBitmap(b);
                sinImagen.setVisibility(GONE);
            }
        }
    }

    /** Una fila blanca por URL, agrupadas por dirección del celular: MJPEG y, debajo, la instantánea. */
    private void pintarDirecciones(List<String> video, List<String> foto) {
        Context c = getContext();
        direcciones.removeAllViews();
        if (video.isEmpty() && foto.isEmpty()) {
            direcciones.addView(Tema.texto(c, "Aparecen al iniciar la cámara.", Tema.Estilo.CUERPO_SM, Tema.GRIS));
            return;
        }
        int n = Math.max(video.size(), foto.size());
        for (int i = 0; i < n; i++) {
            if (i < video.size()) filaUrl(c, "MJPEG", video.get(i));
            if (i < foto.size()) filaUrl(c, "Instantánea", foto.get(i));
        }
    }

    private void filaUrl(Context c, String tipo, String url) {
        LinearLayout f = Tema.fila(c);
        f.setGravity(Gravity.CENTER_VERTICAL);
        f.setBackground(Tema.fondo(c, Tema.BLANCO, Tema.RADIO, Tema.DIVISOR));
        int r = Tema.dp(c, Tema.ESP_S);
        f.setPadding(r, r, r, r);
        LinearLayout textos = Tema.columna(c);
        textos.addView(Tema.texto(c, tipo, Tema.Estilo.ETIQUETA_SM, Tema.GRIS));
        TextView u = Tema.texto(c, url, Tema.Estilo.MONO_SM, Tema.TEXTO);
        u.setTextIsSelectable(true);
        textos.addView(u, Tema.ancho(c, Tema.ESP_XS));
        f.addView(textos, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageButton copiar = Tema.botonIcono(c, R.drawable.ic_content_copy, "Copiar URL " + tipo);
        ((LinearLayout.LayoutParams) copiar.getLayoutParams()).leftMargin = r;
        copiar.setOnClickListener(v -> copiar(tipo, url));
        f.addView(copiar);
        direcciones.addView(f, Tema.ancho(c, direcciones.getChildCount() == 0 ? 0 : Tema.ESP_S));
    }

    private void copiar(String tipo, String url) {
        Context c = getContext();
        ClipboardManager portapapeles = c.getSystemService(ClipboardManager.class);
        if (portapapeles == null) return;
        portapapeles.setPrimaryClip(ClipData.newPlainText("URL " + tipo, url));
        // Desde Android 13 el sistema ya avisa al copiar.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(c, "URL copiada", Toast.LENGTH_SHORT).show();
        }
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

    /** Marco de la vista previa: a todo el ancho, en 4:3 y con radio 8 (recorta la imagen al fondo). */
    private static final class Marco extends FrameLayout {
        Marco(Context c) {
            super(c);
            setClipToOutline(true);
        }

        @Override
        protected void onMeasure(int anchoSpec, int altoSpec) {
            int ancho = MeasureSpec.getSize(anchoSpec);
            super.onMeasure(MeasureSpec.makeMeasureSpec(ancho, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ancho * 3 / 4, MeasureSpec.EXACTLY));
        }
    }
}
