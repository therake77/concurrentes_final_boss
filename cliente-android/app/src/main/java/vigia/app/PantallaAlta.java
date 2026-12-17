package vigia.app;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.List;
import vigia.nucleo.ClienteAlta;
import vigia.nucleo.Entradas;

/** Cliente de alta (arquitectura.md §7): nombre y de 3 a 10 fotos, de la cámara o de archivos. */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaAlta extends ScrollView implements Pantalla {
    /** Lo que solo puede hacer la actividad. */
    interface Fuentes {
        void tomarFoto();

        void elegirFotos();
    }

    private final AplicacionVigia app;
    private final EditText nombre;
    private final LinearLayout tira;
    private final TextView cuenta;
    private final Button camara;
    private final Button archivos;
    private final Button rafaga;
    private final Button alta;
    private final TextView estado;
    private long visto = -1;
    private long altasVistas;

    PantallaAlta(Context c, AplicacionVigia app, Fuentes fuentes) {
        super(c);
        this.app = app;
        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, 16);
        col.setPadding(m, m, m, m);

        col.addView(Tema.titulo(c, "Alta de persona"));
        nombre = Tema.campo(c, "Nombre de la persona",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        col.addView(nombre, Tema.ancho(c, 4));
        cuenta = Tema.texto(c, "", 13, Tema.GRIS, false);
        col.addView(cuenta, Tema.ancho(c, 8));

        HorizontalScrollView desliza = new HorizontalScrollView(c);
        tira = Tema.fila(c);
        desliza.addView(tira);
        col.addView(desliza, Tema.ancho(c, 8));

        LinearLayout origen = Tema.fila(c);
        camara = Tema.botonClaro(c, "Tomar foto");
        archivos = Tema.botonClaro(c, "Elegir de archivos");
        origen.addView(camara, Tema.parte(c, 0));
        LinearLayout.LayoutParams p = Tema.parte(c, 0);
        p.leftMargin = Tema.dp(c, 8);
        origen.addView(archivos, p);
        col.addView(origen, Tema.ancho(c, 12));
        rafaga = Tema.botonClaro(c, "10 fotos de una cámara del sistema");
        col.addView(rafaga, Tema.ancho(c, 8));

        alta = Tema.botonVerde(c, "Dar de alta");
        col.addView(alta, Tema.ancho(c, 12));
        estado = Tema.texto(c, "", 14, Tema.TEXTO, false);
        col.addView(estado, Tema.ancho(c, 12));
        col.addView(Tema.texto(c, "Usa fotos donde salga solo esa persona, de frente y con buena luz. "
                + "Toca una foto para quitarla. Con una cámara del sistema, la persona se pone frente a ella y "
                + "gira la cabeza o se acerca entre foto y foto.", 12, Tema.GRIS, false), Tema.ancho(c, 12));
        addView(col);

        camara.setOnClickListener(v -> fuentes.tomarFoto());
        archivos.setOnClickListener(v -> fuentes.elegirFotos());
        rafaga.setOnClickListener(v -> elegirCamara());
        alta.setOnClickListener(v -> {
            app.alta.darDeAlta(nombre.getText().toString().trim());
            refrescar();
        });
        nombre.addTextChangedListener(new TextWatcher() {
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
                botones();
            }
        });
        altasVistas = app.alta.altas();
        refrescar();
    }

    @Override
    public void refrescar() {
        TareaAlta t = app.alta;
        long cambios = t.cambios();
        if (cambios == visto) return;
        visto = cambios;
        if (t.altas() != altasVistas) {
            altasVistas = t.altas();
            nombre.setText("");
        }
        estado.setText(t.estado());
        estado.setTextColor(t.esError() ? Tema.ROJO : Tema.TEXTO);
        fotos();
        botones();
        String error = t.tomarError();
        if (error != null) {
            new AlertDialog.Builder(getContext()).setTitle("No se registró la persona").setMessage(error)
                    .setPositiveButton("Entendido", null).show();
        }
    }

    private void botones() {
        TareaAlta t = app.alta;
        int n = t.fotos().size();
        String motivo = ClienteAlta.revisar(nombre.getText().toString().trim(), n);
        cuenta.setText(n + " fotos (de " + ClienteAlta.MIN_FOTOS + " a " + ClienteAlta.MAX_FOTOS + ")"
                + (t.preparando() ? " · preparando…" : "") + (motivo == null ? "" : " · " + motivo));
        cuenta.setTextColor(Entradas.bytesUtf8(nombre.getText().toString().trim()) > Entradas.MAX_BYTES_NOMBRE
                ? Tema.ROJO : Tema.GRIS);
        Tema.activar(alta, motivo == null && !t.ocupada());
        Tema.activar(camara, n < ClienteAlta.MAX_FOTOS && !t.ocupada());
        Tema.activar(archivos, n < ClienteAlta.MAX_FOTOS && !t.ocupada());
        Tema.activar(rafaga, n < ClienteAlta.MAX_FOTOS && !t.ocupada() && !t.preparando());
    }

    /** Elige una de las cámaras del catálogo y toma con ella las fotos que falten, una por segundo. */
    private void elegirCamara() {
        Context c = getContext();
        java.util.Map<Integer, String> urls = app.modelo.urlsCamaras();
        java.util.Map<Integer, String> nombres = app.modelo.camaras();
        if (urls.isEmpty()) {
            new AlertDialog.Builder(c).setMessage("No hay cámaras registradas. Ábrelo después de conectar el "
                    + "vigilante, o registra una cámara.").setPositiveButton("Entendido", null).show();
            return;
        }
        Integer[] ids = urls.keySet().toArray(new Integer[0]);
        String[] etiquetas = new String[ids.length];
        for (int i = 0; i < ids.length; i++) {
            String nom = nombres.get(ids[i]);
            etiquetas[i] = ids[i] + "  " + (nom == null ? "" : nom) + "\n" + urls.get(ids[i]);
        }
        int faltan = ClienteAlta.MAX_FOTOS - app.alta.fotos().size();
        new AlertDialog.Builder(c).setTitle(faltan + " fotos, una por segundo: ¿de qué cámara?")
                .setItems(etiquetas, (d, w) -> {
                    app.alta.rafaga(urls.get(ids[w]), faltan, 1000);
                    refrescar();
                })
                .setNegativeButton("Cancelar", null).show();
    }

    private void fotos() {
        Context c = getContext();
        List<File> fotos = app.alta.fotos();
        int senalada = app.alta.fotoSenalada();
        // Solo se vuelven a decodificar si cambió la lista o la foto señalada.
        String firma = fotos + " " + senalada;
        if (firma.equals(tira.getTag())) return;
        tira.setTag(firma);
        tira.removeAllViews();
        for (int i = 0; i < fotos.size(); i++) {
            File f = fotos.get(i);
            LinearLayout marco = Tema.columna(c);
            int borde = Tema.dp(c, 3);
            marco.setPadding(borde, borde, borde, borde);
            marco.setBackgroundColor(i + 1 == senalada ? Tema.ROJO : 0x00000000);
            marco.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView v = new ImageView(c);
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.setBackgroundColor(Tema.GRIS_CLARO);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 4; // las fotos miden como mucho 640 px
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            v.setImageBitmap(b);
            int numero = i + 1;
            v.setContentDescription("Foto " + numero);
            v.setOnClickListener(x -> new AlertDialog.Builder(c).setMessage("¿Quitar la foto " + numero + "?")
                    .setPositiveButton("Quitar", (d, w) -> {
                        app.alta.quitar(f);
                        refrescar();
                    })
                    .setNegativeButton("Cancelar", null).show());
            marco.addView(v, new LinearLayout.LayoutParams(Tema.dp(c, 96), Tema.dp(c, 96)));
            marco.addView(Tema.texto(c, String.valueOf(numero), 12, i + 1 == senalada ? 0xFFFFFFFF : Tema.GRIS, true));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Tema.dp(c, 8);
            tira.addView(marco, p);
        }
    }
}
