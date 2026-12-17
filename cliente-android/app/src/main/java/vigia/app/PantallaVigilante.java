package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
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
 * Detecciones, la tabla del vigilante (D-30): una fila por cara confirmada, en vivo, con miniatura, nombre o
 * «Desconocido», cámara y fecha y hora de la captura. Al tocar una fila se abre el frame ampliado.
 *
 * <p>La cabecera dice primero lo simple («Conectado · N detecciones» o «Sin conexión») y debajo, en mono, el detalle
 * técnico (instancia, dirección, algoritmo, corrida e índice).
 *
 * <p>La lista no se redibuja con cada evento sino a lo sumo 4 veces por segundo, y no mientras se desplaza: una ráfaga
 * de detecciones no congela la interfaz. Si el usuario bajó a mirar filas viejas, se mantiene en ellas.
 */
@SuppressLint("ViewConstructor")
final class PantallaVigilante extends LinearLayout implements Pantalla {
    private final AplicacionVigia app;
    private final Tema.Cabecera cabecera;
    private final ListView lista;
    private final Adaptador adaptador = new Adaptador();
    private final SimpleDateFormat fecha = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault());
    private long visto = -1;
    private boolean desplazando;
    /** Fondo que tiene ahora la cabecera, para no repintarlo cuatro veces por segundo. */
    private int fondoCabecera = Tema.AZUL;

    PantallaVigilante(Context c, AplicacionVigia app, Consumer<Fila> alTocar) {
        super(c);
        this.app = app;
        setOrientation(VERTICAL);

        cabecera = Tema.cabeceraEstado(c);
        addView(cabecera, Tema.ancho(c, 0));

        FrameLayout marco = new FrameLayout(c);
        lista = new ListView(c);
        lista.setAdapter(adaptador);
        lista.setBackgroundColor(Tema.BLANCO);
        lista.setDivider(new ColorDrawable(Tema.DIVISOR));
        lista.setDividerHeight(Tema.dp(c, 1));
        StateListDrawable tocada = new StateListDrawable();
        tocada.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(Tema.GRIS_CLARO));
        tocada.addState(new int[] {}, new ColorDrawable(0));
        lista.setSelector(tocada);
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
        TextView vacio = Tema.texto(c, "Aún no hay detecciones.", Tema.Estilo.CUERPO_MD, Tema.GRIS);
        vacio.setGravity(Gravity.CENTER);
        int r = Tema.dp(c, Tema.ESP_L);
        vacio.setPadding(r, r, r, r);
        marco.setBackgroundColor(Tema.BLANCO);
        marco.addView(lista);
        marco.addView(vacio);
        lista.setEmptyView(vacio);
        addView(marco, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    @Override
    public void refrescar() {
        SesionVigilante s = app.sesion();
        SesionVigilante.Estado e = s == null ? null : s.estado();
        boolean conectado = e != null && e.conectado;
        if (conectado) {
            int n = adaptador.getCount();
            poner(cabecera.titulo, "Conectado · " + n + (n == 1 ? " detección" : " detecciones"));
            poner(cabecera.detalle, "instancia " + e.idNodo + " · " + e.instancia + " · " + e.algoritmo + " · corrida "
                    + e.corrida + " · índice " + app.modelo.ultimoIndice());
        } else {
            poner(cabecera.titulo, "Sin conexión");
            poner(cabecera.detalle, e == null ? "" : e.detalle);
        }
        int fondo = conectado ? Tema.AZUL : Tema.AZUL_OSCURO;
        if (fondo != fondoCabecera) {
            fondoCabecera = fondo;
            cabecera.setBackgroundColor(fondo);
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

    /** El nombre tal como se muestra: «Desconocido» con mayúscula; {@link Fila#nombre()} no se toca. */
    static String nombreVisible(Fila f) {
        String n = f.nombre();
        if (f.persona != null || n.isEmpty()) return n;
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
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
            c.nombre.setText(nombreVisible(f));
            c.nombre.setTextColor(f.persona == null ? Tema.NARANJA : Tema.TEXTO);
            c.lugar.setText(f.camara);
            c.hora.setText(fecha.format(new Date(f.deteccion.horaMs)));
            c.extra.setText(String.format(Locale.getDefault(), "similitud %.2f · índice %d", f.caja().similitud,
                    f.indice));
            poner(c.imagen, app.miniaturas.obtener(f));
            c.imagen.setContentDescription(f.persona == null ? "Rostro desconocido" : "Rostro de " + f.persona);
            return reciclada;
        }

        private View crear(Celda c) {
            Context ctx = getContext();
            LinearLayout fila = Tema.fila(ctx);
            fila.setPadding(Tema.dp(ctx, Tema.ESP_L), Tema.dp(ctx, Tema.ESP_M), Tema.dp(ctx, Tema.ESP_L),
                    Tema.dp(ctx, Tema.ESP_M));
            fila.setGravity(Gravity.TOP);
            c.imagen = new ImageView(ctx);
            c.imagen.setBackground(Tema.fondo(ctx, Tema.GRIS_CLARO, Tema.RADIO));
            c.imagen.setClipToOutline(true); // recorta la foto a las esquinas redondeadas del fondo
            GradientDrawable borde = new GradientDrawable();
            borde.setCornerRadius(Tema.dp(ctx, Tema.RADIO));
            borde.setStroke(Tema.dp(ctx, 1), Tema.DIVISOR);
            c.imagen.setForeground(borde);
            c.imagen.setScaleType(ImageView.ScaleType.CENTER_CROP);
            int lado = Tema.dp(ctx, 72);
            fila.addView(c.imagen, new LayoutParams(lado, lado));
            LinearLayout texto = Tema.columna(ctx);
            texto.setPadding(Tema.dp(ctx, Tema.ESP_M), 0, 0, 0);
            c.nombre = Tema.texto(ctx, "", Tema.Estilo.TITULO_MD, Tema.TEXTO);
            c.lugar = Tema.texto(ctx, "", Tema.Estilo.CUERPO_SM, Tema.TEXTO);
            c.hora = Tema.texto(ctx, "", Tema.Estilo.CUERPO_SM, Tema.GRIS);
            c.extra = Tema.texto(ctx, "", Tema.Estilo.MONO_SM, Tema.GRIS);
            for (TextView t : new TextView[] {c.nombre, c.lugar, c.hora, c.extra}) {
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            }
            texto.addView(c.nombre);
            texto.addView(c.lugar, Tema.ancho(ctx, Tema.ESP_XS));
            texto.addView(c.hora, Tema.ancho(ctx, Tema.ESP_XS));
            texto.addView(c.extra, Tema.ancho(ctx, Tema.ESP_XS));
            fila.addView(texto, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            fila.setTag(c);
            return fila;
        }
    }
}
