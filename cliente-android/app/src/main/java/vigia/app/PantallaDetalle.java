package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import vigia.nucleo.Fila;

/**
 * Lo que se abre al tocar una fila: el frame ampliado (4:3) con la caja y, debajo, los datos de la detección. Mientras
 * el frame baja se ve una barra de progreso en su lugar; si falla, una tarjeta oscura con el motivo y «Reintentar».
 */
@SuppressLint("ViewConstructor")
final class PantallaDetalle extends LinearLayout {
    private final AplicacionVigia app;
    private final Fila fila;
    private final VistaFrame vista;
    private final LinearLayout cargando;
    private final LinearLayout fallo;
    private final TextView motivo;
    private final TextView consejo;

    PantallaDetalle(Context c, AplicacionVigia app, Fila fila, Runnable volver) {
        super(c);
        this.app = app;
        this.fila = fila;
        setOrientation(VERTICAL);
        setBackgroundColor(Tema.NEGRO_CAMARA);
        setClickable(true); // no deja pasar los toques a la lista de debajo

        String nombre = PantallaVigilante.nombreVisible(fila);
        Tema.Cabecera cabecera = Tema.cabecera(c, nombre);
        Button atras = Tema.botonCabecera(c, "‹ Volver");
        atras.setOnClickListener(v -> volver.run());
        cabecera.inicio(atras);
        addView(cabecera, Tema.ancho(c, 0));

        // El frame y los datos, centrados en vertical; con poco alto (p. ej. en horizontal) se desplazan.
        LinearLayout cuerpo = Tema.columna(c);
        cuerpo.setGravity(Gravity.CENTER_VERTICAL);
        int l = Tema.dp(c, Tema.ESP_L);
        cuerpo.setPadding(0, l, 0, l);

        FrameLayout marco = new Marco(c);
        marco.setBackgroundColor(Tema.NEGRO_CAMARA);
        vista = new VistaFrame(c, fila);
        marco.addView(vista);

        cargando = Tema.columna(c);
        cargando.setGravity(Gravity.CENTER_HORIZONTAL);
        ProgressBar barra = Tema.progreso(c);
        barra.setIndeterminate(true);
        cargando.addView(barra, new LayoutParams(Tema.dp(c, 128), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView bajando = Tema.texto(c, "Descargando el frame…", Tema.Estilo.CUERPO_MD, Tema.BLANCO);
        bajando.setGravity(Gravity.CENTER);
        cargando.addView(bajando, Tema.ancho(c, Tema.ESP_M));
        marco.addView(cargando, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        fallo = Tema.columna(c);
        fallo.setBackground(Tema.fondo(c, Tema.TEXTO, Tema.RADIO, Tema.ROJO));
        fallo.setPadding(l, l, l, l);
        fallo.addView(Tema.texto(c, "No se pudo traer el frame:", Tema.Estilo.TITULO_SM, Tema.BLANCO));
        motivo = Tema.texto(c, "", Tema.Estilo.MONO_SM, Tema.SUBTEXTO_CABECERA);
        motivo.setMaxLines(4);
        motivo.setEllipsize(TextUtils.TruncateAt.END);
        fallo.addView(motivo, Tema.ancho(c, Tema.ESP_S));
        Button reintentar = Tema.botonPrincipal(c, "Reintentar");
        reintentar.setOnClickListener(v -> cargar());
        LayoutParams pb = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pb.topMargin = Tema.dp(c, Tema.ESP_M);
        fallo.addView(reintentar, pb);
        FrameLayout.LayoutParams pf = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        pf.leftMargin = pf.rightMargin = l;
        marco.addView(fallo, pf);
        cuerpo.addView(marco, Tema.ancho(c, 0));

        SimpleDateFormat f = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss.SSS", Locale.getDefault());
        LinearLayout datos = Tema.columna(c);
        datos.setPadding(l, 0, l, 0);
        datos.addView(Tema.texto(c, nombre, Tema.Estilo.TITULO_MD, Tema.BLANCO));
        datos.addView(Tema.texto(c, fila.camara, Tema.Estilo.CUERPO_SM, Tema.BLANCO), Tema.ancho(c, Tema.ESP_XS));
        datos.addView(Tema.texto(c, f.format(new Date(fila.deteccion.horaMs)), Tema.Estilo.CUERPO_SM, Tema.BLANCO),
                Tema.ancho(c, Tema.ESP_XS));
        datos.addView(Tema.texto(c, String.format(Locale.getDefault(),
                "similitud %.3f · índice %d · instancia %d · modelo v%d", fila.caja().similitud, fila.indice,
                fila.deteccion.instancia, fila.deteccion.versionModelo), Tema.Estilo.MONO_SM,
                Tema.SUBTEXTO_CABECERA), Tema.ancho(c, Tema.ESP_XS));
        datos.addView(Tema.texto(c, String.format(Locale.getDefault(), "caja %d,%d de %d×%d px", fila.caja().x,
                fila.caja().y, fila.caja().ancho, fila.caja().alto), Tema.Estilo.MONO_SM, Tema.SUBTEXTO_CABECERA),
                Tema.ancho(c, Tema.ESP_XS));
        consejo = Tema.texto(c, "Toca la imagen para acercar o alejar.", Tema.Estilo.CUERPO_SM, Tema.BLANCO);
        datos.addView(consejo, Tema.ancho(c, Tema.ESP_S));
        cuerpo.addView(datos, Tema.ancho(c, Tema.ESP_L));

        ScrollView desplazable = new ScrollView(c);
        desplazable.setFillViewport(true);
        desplazable.addView(cuerpo, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(desplazable, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        cargar();
    }

    private void cargar() {
        cargando.setVisibility(View.VISIBLE);
        fallo.setVisibility(View.GONE);
        consejo.setVisibility(View.INVISIBLE);
        app.miniaturas.frame(fila.deteccion.frame, (b, error) -> {
            cargando.setVisibility(View.GONE);
            if (b != null) {
                vista.mostrar(b);
                consejo.setVisibility(View.VISIBLE);
            } else {
                motivo.setText(error);
                fallo.setVisibility(View.VISIBLE);
            }
        });
    }

    /** Recuadro de 4:3 a todo el ancho, donde va el frame (o la carga o el error en su lugar). */
    private static final class Marco extends FrameLayout {
        Marco(Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int ancho, int alto) {
            int w = MeasureSpec.getSize(ancho);
            super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(w * 3 / 4, MeasureSpec.EXACTLY));
        }
    }
}
