package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import vigia.nucleo.Entradas;

/** Cliente de registros (D-16): {@code MANUAL_ENTRY} de a uno o en masa. */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaRegistros extends ScrollView implements Pantalla {
    private static final int MAX_MASA = 10_000;

    private final AplicacionVigia app;
    private final EditText texto;
    private final TextView contador;
    private final EditText cantidad;
    private final Button uno;
    private final Button copias;
    private final Button lineas;
    private final Button cancelar;
    private final Button reintentar;
    private final TextView resumen;
    private final TextView registro;
    private long visto = -1;

    PantallaRegistros(Context c, AplicacionVigia app) {
        super(c);
        this.app = app;
        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, 16);
        col.setPadding(m, m, m, m);

        col.addView(Tema.titulo(c, "Ocurrencias"));
        texto = Tema.campo(c, "Texto de la ocurrencia",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        texto.setMinLines(2);
        texto.setMaxLines(6);
        col.addView(texto, Tema.ancho(c, 4));
        contador = Tema.texto(c, "0 / 500 bytes", 12, Tema.GRIS, false);
        col.addView(contador);
        uno = Tema.botonVerde(c, "Anotar ocurrencia");
        col.addView(uno, Tema.ancho(c, 8));

        col.addView(Tema.texto(c, "En masa", 16, Tema.AZUL_OSCURO, true), Tema.ancho(c, 20));
        LinearLayout masa = Tema.fila(c);
        cantidad = Tema.campo(c, "cantidad", InputType.TYPE_CLASS_NUMBER);
        cantidad.setText("100");
        masa.addView(cantidad, new LinearLayout.LayoutParams(Tema.dp(c, 96), LinearLayout.LayoutParams.WRAP_CONTENT));
        copias = Tema.botonClaro(c, "Enviar copias numeradas");
        masa.addView(copias, Tema.parte(c, 4));
        col.addView(masa, Tema.ancho(c, 4));
        lineas = Tema.botonClaro(c, "Enviar cada línea como una ocurrencia");
        col.addView(lineas, Tema.ancho(c, 8));

        LinearLayout control = Tema.fila(c);
        cancelar = Tema.botonClaro(c, "Cancelar");
        reintentar = Tema.botonVerde(c, "Reintentar pendientes");
        control.addView(cancelar, Tema.parte(c, 0));
        control.addView(reintentar, Tema.parte(c, 0));
        col.addView(control, Tema.ancho(c, 12));

        resumen = Tema.texto(c, "", 14, Tema.TEXTO, true);
        col.addView(resumen, Tema.ancho(c, 8));
        registro = Tema.texto(c, "", 12, Tema.GRIS, false);
        col.addView(registro, Tema.ancho(c, 8));
        addView(col);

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
        visto = cambios;
        resumen.setText(t.resumen());
        registro.setText(t.registro());
        Tema.activar(uno, !ocupada);
        Tema.activar(copias, !ocupada);
        Tema.activar(lineas, !ocupada);
        cancelar.setVisibility(ocupada ? View.VISIBLE : View.GONE);
        reintentar.setVisibility(!ocupada && t.pendientes() > 0 ? View.VISIBLE : View.GONE);
    }
}
