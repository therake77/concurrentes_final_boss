package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import vigia.nucleo.Fila;

/** Lo que se abre al tocar una fila: el frame ampliado con la caja y los datos de la detección. */
@SuppressLint("ViewConstructor")
final class PantallaDetalle extends LinearLayout {
    private final AplicacionVigia app;
    private final Fila fila;
    private final VistaFrame vista;
    private final TextView aviso;
    private final Button reintentar;

    PantallaDetalle(Context c, AplicacionVigia app, Fila fila, Runnable volver) {
        super(c);
        this.app = app;
        this.fila = fila;
        setOrientation(VERTICAL);
        setBackgroundColor(0xFF000000);
        setClickable(true); // no deja pasar los toques a la lista de debajo

        int m = Tema.dp(c, 12);
        LinearLayout cabecera = Tema.fila(c);
        cabecera.setBackgroundColor(Tema.AZUL);
        cabecera.setPadding(m, m, m, m);
        cabecera.setGravity(Gravity.CENTER_VERTICAL);
        Button atras = Tema.botonClaro(c, "‹ Volver");
        atras.setOnClickListener(v -> volver.run());
        cabecera.addView(atras);
        TextView titulo = Tema.texto(c, fila.nombre(), 18, 0xFFFFFFFF, true);
        titulo.setPadding(m, 0, 0, 0);
        cabecera.addView(titulo);
        addView(cabecera, Tema.ancho(c, 0));

        FrameLayout marco = new FrameLayout(c);
        vista = new VistaFrame(c, fila);
        marco.addView(vista);
        LinearLayout centro = Tema.columna(c);
        centro.setGravity(Gravity.CENTER);
        aviso = Tema.texto(c, "", 15, 0xFFFFFFFF, false);
        aviso.setGravity(Gravity.CENTER);
        reintentar = Tema.botonClaro(c, "Reintentar");
        reintentar.setOnClickListener(v -> cargar());
        centro.addView(aviso);
        centro.addView(reintentar);
        marco.addView(centro, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        addView(marco, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        SimpleDateFormat f = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss.SSS", Locale.getDefault());
        TextView datos = Tema.texto(c, String.format(Locale.getDefault(),
                "%s\n%s\n%s\nsimilitud %.3f · índice %d · instancia %d · modelo v%d\ncaja %d,%d de %d×%d px\n"
                        + "Toca la imagen para acercar o alejar.",
                fila.nombre(), fila.camara, f.format(new Date(fila.deteccion.horaMs)), fila.caja().similitud,
                fila.indice, fila.deteccion.instancia, fila.deteccion.versionModelo, fila.caja().x, fila.caja().y,
                fila.caja().ancho, fila.caja().alto), 13, 0xFFFFFFFF, false);
        datos.setPadding(m, m, m, m);
        addView(datos, Tema.ancho(c, 0));
        cargar();
    }

    private void cargar() {
        aviso.setText("Descargando el frame…");
        aviso.setVisibility(View.VISIBLE);
        reintentar.setVisibility(View.GONE);
        app.miniaturas.frame(fila.deteccion.frame, (b, error) -> {
            if (b != null) {
                vista.mostrar(b);
                aviso.setVisibility(View.GONE);
            } else {
                aviso.setText("No se pudo traer el frame:\n" + error);
                reintentar.setVisibility(View.VISIBLE);
            }
        });
    }
}
