package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import vigia.nucleo.Direccion;

/** Las direcciones de las instancias, guardadas en el dispositivo. */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaAjustes extends ScrollView implements Pantalla {
    PantallaAjustes(Context c, AplicacionVigia app, Runnable alGuardar) {
        super(c);
        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, 16);
        col.setPadding(m, m, m, m);

        col.addView(Tema.titulo(c, "Instancias de MainServer"));
        col.addView(Tema.texto(c, "Una por línea: host:puertoClientes:puertoArchivos", 13, Tema.GRIS, false));
        EditText texto = Tema.campo(c, "192.168.50.11:7001:7201",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        | InputType.TYPE_TEXT_VARIATION_URI);
        texto.setTypeface(Typeface.MONOSPACE);
        texto.setMinLines(4);
        texto.setText(app.textoDirecciones());
        col.addView(texto, Tema.ancho(c, 8));

        LinearLayout preajustes = Tema.fila(c);
        Button laboratorio = Tema.botonClaro(c, "Red del laboratorio");
        Button emulador = Tema.botonClaro(c, "Emulador");
        preajustes.addView(laboratorio, Tema.parte(c, 0));
        LinearLayout.LayoutParams p = Tema.parte(c, 0);
        p.leftMargin = Tema.dp(c, 8);
        preajustes.addView(emulador, p);
        col.addView(preajustes, Tema.ancho(c, 8));

        Button guardar = Tema.botonVerde(c, "Guardar y reconectar");
        col.addView(guardar, Tema.ancho(c, 12));
        Button recargar = Tema.botonClaro(c, "Recargar la tabla de detecciones");
        col.addView(recargar, Tema.ancho(c, 8));

        TextView identidad = Tema.texto(c, "Id de este cliente: " + app.claves.idCliente + "\nOrigen de sus entradas: "
                + app.claves.origen, 12, Tema.GRIS, false);
        identidad.setTextIsSelectable(true);
        col.addView(identidad, Tema.ancho(c, 20));
        addView(col);

        laboratorio.setOnClickListener(v -> texto.setText(Direccion.RED_LABORATORIO));
        emulador.setOnClickListener(v -> texto.setText(Direccion.EMULADOR));
        guardar.setOnClickListener(v -> {
            try {
                app.guardarDirecciones(texto.getText().toString());
                alGuardar.run();
            } catch (IllegalArgumentException e) {
                Toast.makeText(c, e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        recargar.setOnClickListener(v -> {
            if (app.sesion() != null) app.sesion().recargar();
            alGuardar.run();
        });
    }

    @Override
    public void refrescar() {
        // nada cambia solo
    }
}
