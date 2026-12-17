package vigia.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.function.IntConsumer;

/**
 * Colores, tipos, medidas y piezas de la interfaz (vistas en código, como en Dog Messenger). Es el sistema visual del
 * rediseño: paleta, tipografía y piezas que comparten todas las pantallas.
 *
 * <p>Todo se llama desde el hilo de la interfaz; no hay estado compartido salvo los {@link Typeface} de solo lectura.
 */
final class Tema {
    private Tema() {}

    // ------------------------------------------------------------ paleta

    static final int AZUL = 0xFF1E5AA8;
    static final int AZUL_OSCURO = 0xFF143F78;
    static final int AZUL_CLARO = 0xFFE8F0FB;
    /** Acción principal; el texto encima va en {@link #TEXTO} (el blanco no da el contraste). */
    static final int VERDE = 0xFF2EA043;
    /** Desconocido y avisos. */
    static final int NARANJA = 0xFFB45309;
    static final int NARANJA_CLARO = 0xFFFDF0D5;
    /** Error y «en vivo». */
    static final int ROJO = 0xFFB3261E;
    static final int TEXTO = 0xFF1B2430;
    /** Texto secundario. */
    static final int GRIS = 0xFF5F6B7A;
    /** Superficie. */
    static final int BLANCO = 0xFFFFFFFF;
    /** Superficie 2. */
    static final int GRIS_CLARO = 0xFFEEF1F5;
    static final int BORDE = 0xFFCBD2DC;
    static final int DIVISOR = 0xFFE2E6EC;
    static final int DESHABILITADO = 0xFFD8DEE6;
    /** Segunda línea de la cabecera azul. */
    static final int SUBTEXTO_CABECERA = 0xFFD6E3FF;
    /** Caja del rostro sobre el frame. */
    static final int NEON = 0xFF39FF14;
    /** Fondo detrás del video. */
    static final int NEGRO_CAMARA = 0xFF0B0E14;

    // ------------------------------------------------------------ medidas (dp)

    static final int ESP_XS = 4;
    static final int ESP_S = 8;
    static final int ESP_M = 12;
    static final int ESP_L = 16;
    static final int ESP_XL = 24;
    /** Radio de casi todo. */
    static final int RADIO = 8;
    /** Radio de las etiquetas pequeñas (insignias). */
    static final int RADIO_CHICO = 4;
    static final int ALTO_CABECERA = 56;
    static final int ALTO_BARRA = 60;
    static final int ALTO_BOTON = 44;
    static final int ALTO_BOTON_SECUNDARIO = 40;
    static final int ALTO_BOTON_ICONO = 36;
    static final int TAM_ICONO = 20;

    // ------------------------------------------------------------ tipografía

    private static final Typeface NORMAL = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface MEDIO = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface NEGRITA = Typeface.create("sans-serif", Typeface.BOLD);
    private static final Typeface MONO = Typeface.MONOSPACE;

    /** Estilos de texto del rediseño: tamaño en sp, peso e interlineado en sp. */
    enum Estilo {
        TITULO_LG(18, 700, 24, false),
        TITULO_MD(16, 700, 22, false),
        TITULO_SM(14, 700, 20, false),
        CUERPO_MD(14, 400, 20, false),
        CUERPO_SM(13, 400, 18, false),
        ETIQUETA_LG(14, 700, 18, false),
        ETIQUETA_MD(12, 500, 16, false),
        ETIQUETA_SM(12, 400, 14, false),
        MONO_MD(13, 400, 18, true),
        MONO_SM(12, 400, 16, true);

        final float sp;
        final int peso;
        final float interlineadoSp;
        final boolean mono;

        Estilo(float sp, int peso, float interlineadoSp, boolean mono) {
            this.sp = sp;
            this.peso = peso;
            this.interlineadoSp = interlineadoSp;
            this.mono = mono;
        }

        Typeface letra() {
            if (mono) return MONO;
            if (peso >= 700) return NEGRITA;
            if (peso >= 500) return MEDIO;
            return NORMAL;
        }
    }

    /** Aplica tamaño, letra e interlineado; no toca el color. Devuelve la misma vista. */
    static TextView estilo(TextView v, Estilo e) {
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, e.sp);
        v.setTypeface(e.letra());
        float alto = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, e.interlineadoSp,
                v.getResources().getDisplayMetrics());
        // setLineHeight es de la API 28; esto hace lo mismo desde la 26.
        int natural = v.getPaint().getFontMetricsInt(null);
        v.setLineSpacing(Math.max(0, Math.round(alto) - natural), 1f);
        return v;
    }

    /** Pone la letra en negrita sin cambiar el tamaño (p. ej. la pestaña activa o un valor destacado). */
    static TextView negrita(TextView v, boolean si) {
        v.setTypeface(si ? NEGRITA : NORMAL);
        return v;
    }

    // ------------------------------------------------------------ básicos (firmas de antes, se mantienen)

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable fondo(Context c, int color, float radioDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radioDp));
        return g;
    }

    /** Fondo con borde de 1 dp. */
    static GradientDrawable fondo(Context c, int color, float radioDp, int borde) {
        GradientDrawable g = fondo(c, color, radioDp);
        g.setStroke(dp(c, 1), borde);
        return g;
    }

    static TextView texto(Context c, String t, float sp, int color, boolean negrita) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        if (negrita) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    /** Texto con uno de los estilos del rediseño. */
    static TextView texto(Context c, String t, Estilo e, int color) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextColor(color);
        return estilo(v, e);
    }

    /** Título de una sección dentro de la pantalla (no la cabecera). */
    static TextView titulo(Context c, String t) {
        TextView v = texto(c, t, Estilo.TITULO_LG, TEXTO);
        v.setPadding(0, 0, 0, dp(c, ESP_XS));
        return v;
    }

    static LinearLayout columna(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout fila(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    /** Ancho completo, alto según el contenido y un margen arriba. */
    static LinearLayout.LayoutParams ancho(Context c, float margenArribaDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, margenArribaDp);
        return p;
    }

    /** Reparte el ancho de una fila en partes iguales. */
    static LinearLayout.LayoutParams parte(Context c, float margenDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        p.leftMargin = p.rightMargin = dp(c, margenDp);
        return p;
    }

    // ------------------------------------------------------------ cabeceras

    /**
     * Barra azul de arriba. {@link #titulo} es la línea principal; {@link #detalle} solo existe en la cabecera de
     * estado (en la simple es {@code null}). Para cambiar el fondo (p. ej. {@link #AZUL_OSCURO} sin conexión) basta
     * {@code setBackgroundColor}.
     */
    static final class Cabecera extends LinearLayout {
        final TextView titulo;
        final TextView detalle;

        Cabecera(Context c, TextView titulo, TextView detalle) {
            super(c);
            this.titulo = titulo;
            this.detalle = detalle;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackgroundColor(AZUL);
            setMinimumHeight(dp(c, ALTO_CABECERA));
            setPadding(dp(c, ESP_L), dp(c, ESP_M), dp(c, ESP_L), dp(c, ESP_M));
            LinearLayout textos = columna(c);
            textos.addView(titulo);
            if (detalle != null) textos.addView(detalle, ancho(c, ESP_XS));
            addView(textos, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }

        /** Agrega una vista a la derecha del título (p. ej. un {@link Tema#botonIcono}). */
        void accion(View v) {
            LayoutParams p = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.leftMargin = dp(getContext(), ESP_S);
            addView(v, p);
        }

        /** Agrega una vista a la izquierda del título (p. ej. «‹ Volver» con {@link Tema#botonCabecera}). */
        void inicio(View v) {
            LayoutParams p = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = dp(getContext(), ESP_M);
            addView(v, 0, p);
        }
    }

    /** Cabecera simple: barra {@link #AZUL} de 56 dp con el título en blanco (título-lg). */
    static Cabecera cabecera(Context c, String titulo) {
        TextView t = texto(c, titulo, Estilo.TITULO_LG, BLANCO);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return new Cabecera(c, t, null);
    }

    /**
     * Cabecera de estado: {@code titulo} es la línea simple (título-md, blanco) y {@code detalle} la línea técnica
     * (mono-sm, {@link #SUBTEXTO_CABECERA}). Ambas empiezan vacías.
     */
    static Cabecera cabeceraEstado(Context c) {
        TextView linea = texto(c, "", Estilo.TITULO_MD, BLANCO);
        TextView detalle = texto(c, "", Estilo.MONO_SM, SUBTEXTO_CABECERA);
        return new Cabecera(c, linea, detalle);
    }

    // ------------------------------------------------------------ botones

    /** Acción principal: fondo {@link #VERDE}, texto {@link #TEXTO}, 44 dp. */
    static Button botonPrincipal(Context c, String texto) {
        return boton(c, texto, VERDE, translucido(VERDE), 0, TEXTO, ALTO_BOTON);
    }

    /** Acción secundaria: fondo {@link #GRIS_CLARO} con borde {@link #BORDE}, 40 dp; presionado, {@link #DIVISOR}. */
    static Button botonSecundario(Context c, String texto) {
        return boton(c, texto, GRIS_CLARO, DIVISOR, BORDE, TEXTO, ALTO_BOTON_SECUNDARIO);
    }

    /** Acción destructiva (p. ej. «Detener»): fondo {@link #ROJO}, texto blanco, 44 dp. */
    static Button botonPeligro(Context c, String texto) {
        return boton(c, texto, ROJO, translucido(ROJO), 0, BLANCO, ALTO_BOTON);
    }

    /** Botón de texto dentro de la cabecera azul (p. ej. «‹ Volver»): fondo {@link #AZUL_OSCURO}, 36 dp. */
    static Button botonCabecera(Context c, String texto) {
        Button b = boton(c, texto, AZUL_OSCURO, translucido(AZUL_OSCURO), 0, BLANCO, ALTO_BOTON_ICONO);
        b.setPadding(dp(c, ESP_M), 0, dp(c, ESP_M), 0);
        return b;
    }

    /** Alias de antes; ahora es {@link #botonPrincipal}. */
    static Button botonVerde(Context c, String texto) {
        return botonPrincipal(c, texto);
    }

    /** Alias de antes; ahora es {@link #botonSecundario}. */
    static Button botonClaro(Context c, String texto) {
        return botonSecundario(c, texto);
    }

    /**
     * Botón cuadrado de 36 dp con un ícono de 20 dp en {@link #AZUL}, fondo {@link #GRIS_CLARO} y borde {@link #BORDE}
     * (como «copiar URL»). Ya trae sus {@code LayoutParams} de 36×36 dp.
     */
    static ImageButton botonIcono(Context c, int icono, String descripcion) {
        ImageButton b = new ImageButton(c);
        b.setImageResource(icono);
        b.setContentDescription(descripcion);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int r = dp(c, (ALTO_BOTON_ICONO - TAM_ICONO) / 2f);
        b.setPadding(r, r, r, r);
        b.setBackground(estados(c, fondo(c, GRIS_CLARO, RADIO, BORDE), fondo(c, AZUL_CLARO, RADIO, BORDE)));
        b.setImageTintList(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
                new int[] {GRIS, AZUL}));
        b.setStateListAnimator(null);
        int lado = dp(c, ALTO_BOTON_ICONO);
        b.setMinimumWidth(lado);
        b.setMinimumHeight(lado);
        b.setLayoutParams(new LinearLayout.LayoutParams(lado, lado));
        return b;
    }

    /**
     * Activa o desactiva. Los botones de {@code Tema} se pintan desactivados con {@link #DESHABILITADO} y texto
     * {@link #GRIS}; cualquier otro botón se atenúa como antes.
     */
    static void activar(Button b, boolean activo) {
        b.setEnabled(activo);
        boolean propio = b.getBackground() instanceof StateListDrawable;
        b.setAlpha(activo || propio ? 1f : 0.45f);
    }

    private static Button boton(Context c, String texto, int fondo, int presionado, int borde, int color,
            int altoDp) {
        Button b = new Button(c);
        b.setText(texto);
        b.setAllCaps(false);
        estilo(b, Estilo.ETIQUETA_LG);
        b.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
                new int[] {GRIS, color}));
        GradientDrawable normal = borde == 0 ? fondo(c, fondo, RADIO) : fondo(c, fondo, RADIO, borde);
        GradientDrawable abajo = borde == 0 ? fondo(c, presionado, RADIO) : fondo(c, presionado, RADIO, borde);
        b.setBackground(estados(c, normal, abajo));
        b.setStateListAnimator(null);
        int alto = dp(c, altoDp);
        b.setMinHeight(alto);
        b.setMinimumHeight(alto);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(c, ESP_L), 0, dp(c, ESP_L), 0);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    /** Fondo con tres estados: desactivado ({@link #DESHABILITADO}), presionado y normal. */
    private static StateListDrawable estados(Context c, Drawable normal, Drawable presionado) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {-android.R.attr.state_enabled}, fondo(c, DESHABILITADO, RADIO));
        s.addState(new int[] {android.R.attr.state_pressed}, presionado);
        s.addState(new int[] {}, normal);
        return s;
    }

    /** El mismo color con opacidad 0,8 (estado presionado del botón principal). */
    private static int translucido(int color) {
        return (color & 0x00FFFFFF) | 0xCC000000;
    }

    // ------------------------------------------------------------ campos

    /** Campo de texto: fondo blanco, borde {@link #BORDE} de 1 dp, radio 8; con foco, borde {@link #AZUL} de 2 dp. */
    static EditText campo(Context c, String pista, int tipo) {
        EditText e = new EditText(c);
        e.setHint(pista);
        e.setInputType(tipo);
        estilo(e, Estilo.CUERPO_MD);
        e.setTextColor(TEXTO);
        e.setHintTextColor(GRIS);
        GradientDrawable foco = fondo(c, BLANCO, RADIO);
        foco.setStroke(dp(c, 2), AZUL);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {-android.R.attr.state_enabled}, fondo(c, GRIS_CLARO, RADIO, DIVISOR));
        s.addState(new int[] {android.R.attr.state_focused}, foco);
        s.addState(new int[] {}, fondo(c, BLANCO, RADIO, BORDE));
        e.setBackground(s);
        e.setPadding(dp(c, ESP_M), dp(c, 10), dp(c, ESP_M), dp(c, 10));
        e.setMinHeight(dp(c, ALTO_BOTON));
        return e;
    }

    /** Como {@link #campo} pero en mono-md (puertos, direcciones, cantidades, configuración). */
    static EditText campoMono(Context c, String pista, int tipo) {
        EditText e = campo(c, pista, tipo);
        estilo(e, Estilo.MONO_MD);
        return e;
    }

    /** Etiqueta encima de un campo (etiqueta-md, {@link #TEXTO}). */
    static TextView etiquetaCampo(Context c, String t) {
        TextView v = texto(c, t, Estilo.ETIQUETA_MD, TEXTO);
        v.setPadding(0, 0, 0, dp(c, ESP_XS));
        return v;
    }

    // ------------------------------------------------------------ contenedores y adornos

    /** Columna con fondo {@code fondo}, radio 8, borde {@link #DIVISOR} y relleno de 12 dp. */
    static LinearLayout tarjeta(Context c, int fondo) {
        LinearLayout l = columna(c);
        l.setBackground(fondo(c, fondo, RADIO, DIVISOR));
        int r = dp(c, ESP_M);
        l.setPadding(r, r, r, r);
        return l;
    }

    /** Línea horizontal de 1 dp en {@link #DIVISOR}; ya trae sus {@code LayoutParams} (ancho completo). */
    static View divisor(Context c) {
        View v = new View(c);
        v.setBackgroundColor(DIVISOR);
        v.setMinimumHeight(dp(c, 1));
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 1)));
        return v;
    }

    /** Etiqueta pequeña con fondo (p. ej. «Desconocido», «● EN VIVO» o el número sobre una foto): radio 4. */
    static TextView insignia(Context c, String t, int fondo, int texto) {
        TextView v = texto(c, t, Estilo.ETIQUETA_SM, texto);
        v.setBackground(fondo(c, fondo, RADIO_CHICO));
        v.setPadding(dp(c, 6), dp(c, 2), dp(c, 6), dp(c, 2));
        v.setSingleLine(true);
        return v;
    }

    /** Ícono de 20 dp teñido; ya trae sus {@code LayoutParams} de 20×20 dp. */
    static ImageView icono(Context c, int res, int color) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setImageTintList(ColorStateList.valueOf(color));
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int lado = dp(c, TAM_ICONO);
        v.setLayoutParams(new LinearLayout.LayoutParams(lado, lado));
        return v;
    }

    /**
     * Ícono teñido como {@link Drawable} de 20 dp, para {@code setCompoundDrawablesRelative} (con límites ya puestos).
     */
    static Drawable dibujo(Context c, int res, int color) {
        Drawable d = c.getDrawable(res).mutate();
        d.setTint(color);
        int lado = dp(c, TAM_ICONO);
        d.setBounds(0, 0, lado, lado);
        return d;
    }

    /** Barra de progreso horizontal del SDK en {@link #AZUL} sobre {@link #DIVISOR}; máximo 100 por omisión. */
    static ProgressBar progreso(Context c) {
        ProgressBar p = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        p.setProgressTintList(ColorStateList.valueOf(AZUL));
        p.setProgressBackgroundTintList(ColorStateList.valueOf(DIVISOR));
        p.setIndeterminateTintList(ColorStateList.valueOf(AZUL));
        return p;
    }

    // ------------------------------------------------------------ selector segmentado

    /**
     * Selector de dos opciones (p. ej. Trasera / Frontal). La elegida va sobre {@link #BLANCO} en {@link #AZUL} y
     * negrita; la otra en {@link #GRIS}. Mide 40 dp de alto.
     */
    static final class Segmentado extends LinearLayout {
        private final TextView[] opciones = new TextView[2];
        private int elegido;
        private IntConsumer oyente;

        Segmentado(Context c, String a, String b) {
            super(c);
            setOrientation(HORIZONTAL);
            setBackground(fondo(c, GRIS_CLARO, RADIO, DIVISOR));
            int r = dp(c, ESP_XS);
            setPadding(r, r, r, r);
            String[] textos = {a, b};
            for (int i = 0; i < 2; i++) {
                int n = i;
                TextView t = texto(c, textos[i], Estilo.ETIQUETA_MD, GRIS);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setClickable(true);
                t.setOnClickListener(v -> {
                    if (!isEnabled() || n == elegido) return;
                    elegir(n);
                    if (oyente != null) oyente.accept(n);
                });
                opciones[i] = t;
                addView(t, new LayoutParams(0, dp(c, ALTO_BOTON_SECUNDARIO - 2 * ESP_XS), 1));
            }
            elegir(0);
        }

        /** 0 o 1. */
        int elegido() {
            return elegido;
        }

        /** Cambia la opción elegida sin avisar al oyente. */
        void elegir(int i) {
            elegido = i == 0 ? 0 : 1;
            for (int k = 0; k < 2; k++) {
                TextView t = opciones[k];
                boolean si = k == elegido;
                t.setTextColor(si ? AZUL : GRIS);
                t.setTypeface(si ? NEGRITA : MEDIO);
                t.setBackground(si ? fondo(getContext(), BLANCO, RADIO, DIVISOR) : null);
            }
        }

        /** Se llama con 0 o 1 cuando el usuario toca la otra opción. */
        void alCambiar(IntConsumer oyente) {
            this.oyente = oyente;
        }

        @Override
        public void setEnabled(boolean activo) {
            super.setEnabled(activo);
            for (TextView t : opciones) t.setEnabled(activo);
            setAlpha(activo ? 1f : 0.6f);
        }
    }

    static Segmentado segmentado(Context c, String a, String b) {
        return new Segmentado(c, a, b);
    }
}
