package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import vigia.nucleo.Entradas;

/**
 * Ocurrencias (D-16): {@code MANUAL_ENTRY} de a una o en masa. Cabecera simple fija y, debajo, el contenido con
 * desplazamiento: texto y «Anotar ocurrencia», la sección «En masa», el resumen, la barra de progreso y el historial.
 */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaRegistros extends LinearLayout implements Pantalla {
    private static final int MAX_MASA = 10_000;

    private final AplicacionVigia app;
    private final EditText texto;
    private final TextView contador;
    private final EditText cantidad;
    private final Button uno;
    private final Button copias;
    private final Button lineas;
    private final LinearLayout control;
    private final Button cancelar;
    private final Button reintentar;
    private final TextView resumen;
    private final TextView nota;
    private final ProgressBar barra;
    private final LinearLayout historial;
    private final List<TextView> filas = new ArrayList<>();
    private long visto = -1;

    PantallaRegistros(Context c, AplicacionVigia app) {
        super(c);
        this.app = app;
        setOrientation(VERTICAL);
        setBackgroundColor(Tema.BLANCO);
        addView(Tema.cabecera(c, "Ocurrencias"), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, Tema.ESP_L);
        col.setPadding(m, m, m, m);

        // Una ocurrencia
        texto = Tema.campo(c, "Texto de la ocurrencia",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        texto.setGravity(Gravity.TOP | Gravity.START);
        texto.setMinLines(3);
        texto.setMaxLines(6);
        col.addView(texto, Tema.ancho(c, 0));
        contador = Tema.texto(c, "0 / 500 bytes", Tema.Estilo.ETIQUETA_SM, Tema.GRIS);
        contador.setGravity(Gravity.END);
        col.addView(contador, Tema.ancho(c, Tema.ESP_XS));
        uno = Tema.botonPrincipal(c, "Anotar ocurrencia");
        col.addView(uno, Tema.ancho(c, Tema.ESP_S));

        View linea = Tema.divisor(c);
        ((LayoutParams) linea.getLayoutParams()).topMargin = Tema.dp(c, Tema.ESP_L);
        col.addView(linea);

        // En masa
        col.addView(Tema.texto(c, "En masa", Tema.Estilo.TITULO_MD, Tema.TEXTO), Tema.ancho(c, Tema.ESP_L));
        col.addView(Tema.etiquetaCampo(c, "cantidad"), Tema.ancho(c, Tema.ESP_S));
        cantidad = Tema.campoMono(c, "", InputType.TYPE_CLASS_NUMBER);
        cantidad.setText("100");
        col.addView(cantidad, Tema.ancho(c, 0));
        copias = Tema.botonSecundario(c, "Enviar copias numeradas");
        col.addView(copias, Tema.ancho(c, Tema.ESP_M));
        lineas = Tema.botonSecundario(c, "Enviar cada línea como una ocurrencia");
        col.addView(lineas, Tema.ancho(c, Tema.ESP_S));

        control = Tema.fila(c);
        cancelar = Tema.botonSecundario(c, "Cancelar");
        reintentar = Tema.botonPrincipal(c, "Reintentar pendientes");
        control.addView(cancelar, columna(c, 0, Tema.ESP_XS));
        control.addView(reintentar, columna(c, Tema.ESP_XS, 0));
        col.addView(control, Tema.ancho(c, Tema.ESP_M));

        // Resumen, progreso e historial
        resumen = Tema.texto(c, "", Tema.Estilo.TITULO_SM, Tema.TEXTO);
        col.addView(resumen, Tema.ancho(c, Tema.ESP_L));
        nota = Tema.texto(c, "", Tema.Estilo.CUERPO_SM, Tema.NARANJA);
        col.addView(nota, Tema.ancho(c, Tema.ESP_XS));
        barra = Tema.progreso(c);
        col.addView(barra, Tema.ancho(c, Tema.ESP_S));
        historial = Tema.columna(c);
        col.addView(historial, Tema.ancho(c, Tema.ESP_S));

        ScrollView desliza = new ScrollView(c);
        desliza.addView(col);
        addView(desliza, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        texto.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int d) {
                // no hace falta
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int d) {
                // no hace falta
            }

            @Override
            public void afterTextChanged(Editable s) {
                int n = Entradas.bytesUtf8(s.toString());
                contador.setText(n + " / 500 bytes");
                contador.setTextColor(n > Entradas.MAX_BYTES_TEXTO ? Tema.ROJO : Tema.GRIS);
            }
        });
        uno.setOnClickListener(v -> {
            List<String> l = new ArrayList<>();
            l.add(texto.getText().toString().trim());
            if (enviar(l)) texto.setText("");
        });
        copias.setOnClickListener(v -> enviarCopias());
        lineas.setOnClickListener(v -> {
            List<String> l = new ArrayList<>();
            for (String s : texto.getText().toString().split("\n")) if (!s.trim().isEmpty()) l.add(s.trim());
            if (enviar(l)) texto.setText("");
        });
        cancelar.setOnClickListener(v -> app.registros.cancelar());
        reintentar.setOnClickListener(v -> app.registros.reintentar());
        refrescar();
    }

    /** Media fila de alto parejo (el botón principal mide 44 dp y el secundario 40). */
    private static LayoutParams columna(Context c, int izquierdaDp, int derechaDp) {
        LayoutParams p = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        p.leftMargin = Tema.dp(c, izquierdaDp);
        p.rightMargin = Tema.dp(c, derechaDp);
        return p;
    }

    private void enviarCopias() {
        int n;
        try {
            n = Integer.parseInt(cantidad.getText().toString().trim());
        } catch (NumberFormatException e) {
            n = 0;
        }
        if (n < 1 || n > MAX_MASA) {
            avisar("La cantidad debe ir de 1 a " + MAX_MASA + ".");
            return;
        }
        String base = texto.getText().toString().trim();
        if (base.isEmpty()) base = "Ocurrencia de prueba";
        List<String> l = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            String sufijo = " #" + i;
            l.add(Entradas.recortarUtf8(base, Entradas.MAX_BYTES_TEXTO - sufijo.length()) + sufijo);
        }
        enviar(l);
    }

    private boolean enviar(List<String> textos) {
        if (textos.isEmpty() || textos.get(0).isEmpty()) {
            avisar("Escribe el texto de la ocurrencia.");
            return false;
        }
        if (textos.size() > MAX_MASA) {
            avisar("Como máximo " + MAX_MASA + " ocurrencias por envío.");
            return false;
        }
        for (String t : textos) {
            if (Entradas.bytesUtf8(t) > Entradas.MAX_BYTES_TEXTO) {
                avisar("Cada ocurrencia puede medir hasta 500 bytes.");
                return false;
            }
        }
        app.registros.enviar(textos);
        refrescar();
        return true;
    }

    private void avisar(String t) {
        Toast.makeText(getContext(), t, Toast.LENGTH_LONG).show();
    }

    @Override
    public void refrescar() {
        TareaRegistros t = app.registros;
        long cambios = t.cambios();
        boolean ocupada = t.ocupada();
        if (cambios == visto && !ocupada) return;
        int total = t.total();
        // Mientras envía, el tiempo y el ritmo cambian aunque no llegue ninguna respuesta.
        resumen.setText(t.resumen());
        resumen.setVisibility(total > 0 ? VISIBLE : GONE);
        if (cambios == visto) return;
        visto = cambios;
        String n = t.nota();
        nota.setText(n);
        nota.setVisibility(n.isEmpty() ? GONE : VISIBLE);
        barra.setMax(Math.max(1, total));
        barra.setProgress(t.resueltos());
        barra.setVisibility(total > 0 ? VISIBLE : GONE);
        pintarHistorial(t.historial());
        Tema.activar(uno, !ocupada);
        Tema.activar(copias, !ocupada);
        Tema.activar(lineas, !ocupada);
        control.setVisibility(total > 0 ? VISIBLE : GONE);
        Tema.activar(cancelar, ocupada);
        Tema.activar(reintentar, !ocupada && t.pendientes() > 0);
    }

    /** Una fila mono-sm por línea, cada una con su divisor arriba; las filas se reutilizan. */
    private void pintarHistorial(List<String> l) {
        Context c = getContext();
        while (filas.size() < l.size()) {
            historial.addView(Tema.divisor(c));
            TextView f = Tema.texto(c, "", Tema.Estilo.MONO_SM, Tema.GRIS);
            int r = Tema.dp(c, Tema.ESP_XS);
            f.setPadding(0, r, 0, r);
            historial.addView(f, Tema.ancho(c, 0));
            filas.add(f);
        }
        for (int i = 0; i < filas.size(); i++) {
            TextView f = filas.get(i);
            boolean hay = i < l.size();
            if (hay) f.setText(l.get(i));
            int v = hay ? VISIBLE : GONE;
            f.setVisibility(v);
            historial.getChildAt(2 * i).setVisibility(v);
        }
        historial.setVisibility(l.isEmpty() ? GONE : VISIBLE);
    }
}
