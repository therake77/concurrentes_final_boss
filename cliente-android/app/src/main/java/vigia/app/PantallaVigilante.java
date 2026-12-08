package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import vigia.nucleo.Fila;
import vigia.nucleo.SesionVigilante;

/**
 * La tabla del vigilante (D-30): una fila por cara confirmada, en vivo, con miniatura, nombre o «desconocido», cámara y
 * fecha y hora de la captura. Al tocar una fila se abre el frame ampliado.
 *
 * <p>La lista no se redibuja con cada evento sino a lo sumo 4 veces por segundo, y no mientras se desplaza: una ráfaga
 * de detecciones no congela la interfaz. Si el usuario bajó a mirar filas viejas, se mantiene en ellas.
 */
@SuppressLint("ViewConstructor")
final class PantallaVigilante extends LinearLayout implements Pantalla {
    private final AplicacionVigia app;
    private final TextView estado;
    private final TextView detalle;
    private final ListView lista;
    private final Adaptador adaptador = new Adaptador();
    private final SimpleDateFormat fecha = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault());
    private long visto = -1;
    private boolean desplazando;

    PantallaVigilante(Context c, AplicacionVigia app, Consumer<Fila> alTocar) {
        super(c);
        this.app = app;
        setOrientation(VERTICAL);

        LinearLayout cabecera = Tema.columna(c);
        cabecera.setBackgroundColor(Tema.AZUL);
        int m = Tema.dp(c, 12);
        cabecera.setPadding(m, m, m, m);
        estado = Tema.texto(c, "", 16, 0xFFFFFFFF, true);
        detalle = Tema.texto(c, "", 12, 0xFFD6E4F7, false);
        cabecera.addView(estado);
        cabecera.addView(detalle);
        addView(cabecera, Tema.ancho(c, 0));

        FrameLayout marco = new FrameLayout(c);
        lista = new ListView(c);
        lista.setAdapter(adaptador);
        lista.setDivider(new ColorDrawable(Tema.GRIS_CLARO));
        lista.setDividerHeight(Tema.dp(c, 1));
        lista.setOnItemClickListener((l, v, posicion, id) -> alTocar.accept(adaptador.getItem(posicion)));
        lista.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView v, int s) {
                desplazando = s != SCROLL_STATE_IDLE;
            }

            @Override
            public void onScroll(AbsListView v, int primero, int visibles, int total) {
                // no hace falta
            }
        });
        TextView vacio = Tema.texto(c, "Aún no hay detecciones.", 16, Tema.GRIS, false);
        vacio.setGravity(Gravity.CENTER);
        marco.addView(lista);
        marco.addView(vacio);
        lista.setEmptyView(vacio);
        addView(marco, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    @Override
    public void refrescar() {
        SesionVigilante s = app.sesion();
        SesionVigilante.Estado e = s == null ? null : s.estado();
        if (e != null && e.conectado) {
            poner(estado, "● Conectado a la instancia " + e.idNodo);
            poner(detalle, e.instancia + " · " + e.algoritmo + " · corrida " + e.corrida + " · índice "
                    + app.modelo.ultimoIndice() + " · " + adaptador.getCount() + " filas");
        } else {
            poner(estado, "○ Sin conexión");
            poner(detalle, e == null ? "" : e.detalle);
        }
        long cambios = app.modelo.cambios();
        if (cambios != visto && !desplazando) {
            visto = cambios;
            actualizarLista();
        }
    }

    private static void poner(TextView v, String t) {
        if (!t.contentEquals(v.getText())) v.setText(t);
    }

    private void actualizarLista() {
        int primero = lista.getFirstVisiblePosition();
        View v = lista.getChildAt(0);
        int arriba = v == null ? 0 : v.getTop() - lista.getPaddingTop();
        boolean alPrincipio = primero == 0 && arriba >= 0;
        long ancla = alPrincipio || primero >= adaptador.getCount() ? -1 : adaptador.getItem(primero).clave();
        adaptador.filas = app.modelo.filas();
        adaptador.notifyDataSetChanged();
        if (ancla >= 0) lista.setSelectionFromTop(adaptador.posicion(ancla), arriba);
        else if (alPrincipio) lista.setSelection(0);
    }

    /** Llegó una miniatura: se ponen las de las filas visibles sin redibujar la lista. */
    void pintarMiniaturas() {
        for (int i = 0; i < lista.getChildCount(); i++) {
            Object t = lista.getChildAt(i).getTag();
            if (t instanceof Celda) {
                Celda c = (Celda) t;
                if (c.fila != null && c.imagen.getDrawable() == null) poner(c.imagen, app.miniaturas.obtener(c.fila));
            }
        }
    }

    private static void poner(ImageView v, Bitmap b) {
        // setImageBitmap(null) deja un dibujo vacío y la fila ya no se distinguiría de una con miniatura.
        if (b == null) v.setImageDrawable(null);
        else v.setImageBitmap(b);
    }

    private static final class Celda {
        ImageView imagen;
        TextView nombre;
        TextView lugar;
        TextView hora;
        TextView extra;
        Fila fila;
    }

    private final class Adaptador extends BaseAdapter {
        List<Fila> filas = new ArrayList<>();

        @Override
        public int getCount() {
            return filas.size();
        }

        @Override
        public Fila getItem(int i) {
            return filas.get(i);
        }

        @Override
        public long getItemId(int i) {
            return filas.get(i).clave();
        }

        @Override
        public boolean hasStableIds() {
            return true;
        }

        /** Posición de una fila (van de la clave mayor a la menor); si ya se descartó, la más cercana. */
        int posicion(long clave) {
            int a = 0;
            int b = filas.size() - 1;
            while (a < b) {
                int medio = (a + b) / 2;
                if (filas.get(medio).clave() > clave) a = medio + 1;
                else b = medio;
            }
            return a;
        }

        @Override
        public View getView(int i, View reciclada, ViewGroup padre) {
            Celda c;
            if (reciclada == null) {
                c = new Celda();
                reciclada = crear(c);
            } else {
                c = (Celda) reciclada.getTag();
            }
            Fila f = filas.get(i);
            c.fila = f;
            c.nombre.setText(f.nombre());
            c.nombre.setTextColor(f.persona == null ? Tema.NARANJA : Tema.TEXTO);
            c.lugar.setText(f.camara);
            c.hora.setText(fecha.format(new Date(f.deteccion.horaMs)));
            c.extra.setText(String.format(Locale.getDefault(), "similitud %.2f · índice %d", f.caja().similitud,
                    f.indice));
            poner(c.imagen, app.miniaturas.obtener(f));
            c.imagen.setContentDescription("Rostro de " + f.nombre());
            return reciclada;
        }

        private View crear(Celda c) {
            Context ctx = getContext();
            LinearLayout fila = Tema.fila(ctx);
            int m = Tema.dp(ctx, 10);
            fila.setPadding(m, m, m, m);
            fila.setGravity(Gravity.CENTER_VERTICAL);
            c.imagen = new ImageView(ctx);
            c.imagen.setBackgroundColor(Tema.GRIS_CLARO);
            c.imagen.setScaleType(ImageView.ScaleType.CENTER_CROP);
            int lado = Tema.dp(ctx, 72);
            fila.addView(c.imagen, new LayoutParams(lado, lado));
            LinearLayout texto = Tema.columna(ctx);
            texto.setPadding(m, 0, 0, 0);
            c.nombre = Tema.texto(ctx, "", 17, Tema.TEXTO, true);
            c.lugar = Tema.texto(ctx, "", 14, Tema.TEXTO, false);
            c.hora = Tema.texto(ctx, "", 14, Tema.GRIS, false);
            c.extra = Tema.texto(ctx, "", 11, Tema.GRIS, false);
            texto.addView(c.nombre);
            texto.addView(c.lugar);
            texto.addView(c.hora);
            texto.addView(c.extra);
            fila.addView(texto, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            fila.setTag(c);
            return fila;
        }
    }
}
