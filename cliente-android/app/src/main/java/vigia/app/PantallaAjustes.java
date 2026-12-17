package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import vigia.nucleo.Direccion;

/** Las direcciones de las instancias, guardadas en el dispositivo. Todo en el hilo de la interfaz. */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaAjustes extends LinearLayout implements Pantalla {
    PantallaAjustes(Context c, AplicacionVigia app, Runnable alGuardar) {
        super(c);
        setOrientation(VERTICAL);
        addView(Tema.cabecera(c, "Ajustes"), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView desliza = new ScrollView(c);
        // Llena el alto: así el pie con el id queda abajo cuando sobra lugar.
        desliza.setFillViewport(true);
        addView(desliza, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, Tema.ESP_L);
        col.setPadding(m, m, m, m);
        desliza.addView(col, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        col.addView(Tema.texto(c, "Servidores", Tema.Estilo.TITULO_MD, Tema.TEXTO));
        col.addView(Tema.texto(c, "Instancias de MainServer, una por línea.", Tema.Estilo.CUERPO_SM, Tema.GRIS),
                Tema.ancho(c, Tema.ESP_XS));
        col.addView(Tema.texto(c, "host:puertoClientes:puertoArchivos", Tema.Estilo.MONO_SM, Tema.GRIS),
                Tema.ancho(c, 2));
        EditText texto = Tema.campoMono(c, "192.168.50.11:7001:7201",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        | InputType.TYPE_TEXT_VARIATION_URI);
        texto.setMinLines(5);
        texto.setGravity(Gravity.TOP | Gravity.START);
        texto.setContentDescription("Instancias de MainServer");
        texto.setText(app.textoDirecciones());
        col.addView(texto, Tema.ancho(c, Tema.ESP_M));

        LinearLayout preajustes = Tema.fila(c);
        Button laboratorio = Tema.botonSecundario(c, "Red del laboratorio");
        Button emulador = Tema.botonSecundario(c, "Emulador");
        preajustes.addView(laboratorio, Tema.parte(c, 0));
        LinearLayout.LayoutParams p = Tema.parte(c, 0);
        p.leftMargin = Tema.dp(c, Tema.ESP_S);
        preajustes.addView(emulador, p);
        col.addView(preajustes, Tema.ancho(c, Tema.ESP_M));

        Button guardar = Tema.botonPrincipal(c, "Guardar y reconectar");
        col.addView(guardar, Tema.ancho(c, Tema.ESP_M));
        Button recargar = Tema.botonSecundario(c, "Recargar la tabla de detecciones");
        col.addView(recargar, Tema.ancho(c, Tema.ESP_S));

        // Pie: hueco elástico, divisor y los datos de este cliente en mono-sm seleccionable.
        col.addView(new View(c), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        View linea = Tema.divisor(c);
        ((LinearLayout.LayoutParams) linea.getLayoutParams()).topMargin = Tema.dp(c, Tema.ESP_XL);
        col.addView(linea);
        TextView id = Tema.texto(c, "Id de este cliente: " + app.claves.idCliente, Tema.Estilo.MONO_SM, Tema.GRIS);
        id.setTextIsSelectable(true);
        col.addView(id, Tema.ancho(c, Tema.ESP_M));
        TextView origen = Tema.texto(c, "Origen de sus entradas: " + app.claves.origen, Tema.Estilo.MONO_SM,
                Tema.GRIS);
        origen.setTextIsSelectable(true);
        col.addView(origen, Tema.ancho(c, Tema.ESP_XS));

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
