package vigia.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colores, medidas y piezas de la interfaz (vistas en código, como en Dog Messenger). */
final class Tema {
    private Tema() {}

    static final int AZUL = 0xFF1E5AA8;
    static final int AZUL_OSCURO = 0xFF143F78;
    static final int AZUL_CLARO = 0xFFE8F0FB;
    static final int VERDE = 0xFF2EA043;
    static final int NARANJA = 0xFFB45309;
    static final int ROJO = 0xFFB3261E;
    static final int GRIS = 0xFF5F6B7A;
    static final int GRIS_CLARO = 0xFFEEF1F5;
    static final int TEXTO = 0xFF1B2430;

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable fondo(Context c, int color, float radioDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radioDp));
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

    /** Botón de la acción principal. */
    static Button botonVerde(Context c, String texto) {
        return boton(c, texto, VERDE, Color.WHITE);
    }

    static Button botonClaro(Context c, String texto) {
        return boton(c, texto, AZUL_CLARO, AZUL_OSCURO);
    }

    private static Button boton(Context c, String texto, int fondo, int color) {
        Button b = new Button(c);
        b.setText(texto);
        b.setAllCaps(false);
        b.setTextColor(color);
        b.setTextSize(15);
        b.setBackground(fondo(c, fondo, 8));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(c, 48));
        b.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8));
        return b;
    }

    /** Desactivado se ve atenuado. */
    static void activar(Button b, boolean activo) {
        b.setEnabled(activo);
        b.setAlpha(activo ? 1f : 0.45f);
    }

    static EditText campo(Context c, String pista, int tipo) {
        EditText e = new EditText(c);
        e.setHint(pista);
        e.setInputType(tipo);
        e.setTextSize(16);
        e.setTextColor(TEXTO);
        return e;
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

    static TextView titulo(Context c, String t) {
        TextView v = texto(c, t, 20, AZUL_OSCURO, true);
        v.setPadding(0, 0, 0, dp(c, 4));
        return v;
    }
}
