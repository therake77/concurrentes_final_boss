package vigia.app;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.List;
import java.util.Map;
import vigia.nucleo.ClienteAlta;
import vigia.nucleo.Entradas;

/**
 * Personas (arquitectura.md §7): nombre y de {@link ClienteAlta#MIN_FOTOS} a {@link ClienteAlta#MAX_FOTOS} fotos, de
 * la cámara, de archivos o de una cámara del sistema. La cabecera queda fija y el formulario se desplaza debajo.
 *
 * <p><b>Hilos:</b> ninguno; todo corre en el hilo de la interfaz y lee el estado de {@link TareaAlta}.
 */
@SuppressLint({"ViewConstructor", "SetTextI18n"})
final class PantallaAlta extends LinearLayout implements Pantalla {
    /** Lo que solo puede hacer la actividad. */
    interface Fuentes {
        void tomarFoto();

        void elegirFotos();
    }

    /** Lado de cada foto de la tira, en dp. */
    private static final int LADO_FOTO = 72;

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
        setOrientation(VERTICAL);
        setBackgroundColor(Tema.BLANCO);
        addView(Tema.cabecera(c, "Nueva persona"),
                new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView desplaza = new ScrollView(c);
        desplaza.setFillViewport(true);
        addView(desplaza, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout col = Tema.columna(c);
        int m = Tema.dp(c, Tema.ESP_L);
        col.setPadding(m, m, m, m);
        desplaza.addView(col);

        // Nombre y, debajo, cuántas fotos hay.
        col.addView(Tema.etiquetaCampo(c, "Nombre de la persona"));
        nombre = Tema.campo(c, "Nombre de la persona",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        col.addView(nombre, Tema.ancho(c, 0));
        cuenta = Tema.texto(c, "", Tema.Estilo.CUERPO_SM, Tema.GRIS);
        col.addView(cuenta, Tema.ancho(c, Tema.ESP_XS));

        // Tira de fotos con los huecos que faltan hasta el mínimo.
        HorizontalScrollView desliza = new HorizontalScrollView(c);
        desliza.setHorizontalScrollBarEnabled(false);
        tira = Tema.fila(c);
        desliza.addView(tira);
        col.addView(desliza, Tema.ancho(c, Tema.ESP_L));

        // De dónde salen las fotos.
        LinearLayout origen = Tema.fila(c);
        camara = Tema.botonSecundario(c, "Tomar foto");
        archivos = Tema.botonSecundario(c, "Elegir de archivos");
        origen.addView(camara, Tema.parte(c, 0));
        LinearLayout.LayoutParams p = Tema.parte(c, 0);
        p.leftMargin = Tema.dp(c, Tema.ESP_S);
        origen.addView(archivos, p);
        col.addView(origen, Tema.ancho(c, Tema.ESP_L));
        rafaga = Tema.botonSecundario(c, ClienteAlta.MAX_FOTOS + " fotos de una cámara del sistema");
        col.addView(rafaga, Tema.ancho(c, Tema.ESP_S));

        // Envío, estado y consejo.
        alta = Tema.botonPrincipal(c, "Agregar persona");
        col.addView(alta, Tema.ancho(c, Tema.ESP_L));
        estado = Tema.texto(c, "", Tema.Estilo.CUERPO_SM, Tema.AZUL);
        estado.setCompoundDrawablePadding(Tema.dp(c, Tema.ESP_S));
        estado.setGravity(Gravity.CENTER_VERTICAL);
        estado.setVisibility(GONE);
        col.addView(estado, Tema.ancho(c, Tema.ESP_S));
        col.addView(Tema.texto(c, "Usa fotos donde salga solo esa persona, de frente y con buena luz. "
                + "Toca una foto para quitarla. Con una cámara del sistema, la persona se pone frente a ella y "
                + "gira la cabeza o se acerca entre foto y foto.", Tema.Estilo.CUERPO_SM, Tema.GRIS),
                Tema.ancho(c, Tema.ESP_S));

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
        String texto = t.estado();
        estado.setText(texto);
        estado.setVisibility(texto.isEmpty() ? GONE : VISIBLE);
        estado.setTextColor(t.esError() ? Tema.ROJO : t.ocupada() ? Tema.AZUL : Tema.TEXTO);
        estado.setCompoundDrawablesRelative(
                t.exito() ? Tema.dibujo(getContext(), R.drawable.ic_check_circle, Tema.VERDE) : null, null, null, null);
        fotos();
        botones();
        String error = t.tomarError();
        if (error != null) {
            new AlertDialog.Builder(getContext()).setTitle("No se agregó la persona").setMessage(error)
                    .setPositiveButton("Entendido", null).show();
        }
    }

    private void botones() {
        TareaAlta t = app.alta;
        int n = t.fotos().size();
        String motivo = ClienteAlta.revisar(nombre.getText().toString().trim(), n);
        cuenta.setText((n == 1 ? "1 foto" : n + " fotos") + " (de " + ClienteAlta.MIN_FOTOS + " a "
                + ClienteAlta.MAX_FOTOS + ")" + (t.preparando() ? " · preparando…" : "")
                + (motivo == null ? "" : " · " + motivo));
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
        Map<Integer, String> urls = app.modelo.urlsCamaras();
        Map<Integer, String> nombres = app.modelo.camaras();
        if (urls.isEmpty()) {
            new AlertDialog.Builder(c).setMessage("Todavía no hay cámaras. Ábrelo después de conectarte en "
                    + "Detecciones, o agrega una cámara.").setPositiveButton("Entendido", null).show();
            return;
        }
        int faltan = ClienteAlta.MAX_FOTOS - app.alta.fotos().size();

        LinearLayout caja = Tema.columna(c);
        int r = Tema.dp(c, Tema.ESP_L);
        caja.setPadding(r, r, r, r);
        caja.addView(Tema.texto(c, faltan + " fotos, una por segundo: ¿de qué cámara?", Tema.Estilo.TITULO_MD,
                Tema.TEXTO));
        LinearLayout lista = Tema.columna(c);
        caja.addView(lista, Tema.ancho(c, Tema.ESP_M));
        lista.addView(Tema.divisor(c));
        Button cancelar = Tema.botonSecundario(c, "Cancelar");
        LinearLayout pie = Tema.fila(c);
        pie.setGravity(Gravity.END);
        pie.addView(cancelar);
        caja.addView(pie, Tema.ancho(c, Tema.ESP_M));
        ScrollView desplaza = new ScrollView(c);
        desplaza.addView(caja);

        AlertDialog dialogo = new AlertDialog.Builder(c).setView(desplaza).create();
        for (Map.Entry<Integer, String> e : urls.entrySet()) {
            String nom = nombres.get(e.getKey());
            String url = e.getValue();
            View fila = filaCamara(c, e.getKey() + (nom == null || nom.isEmpty() ? "" : " · " + nom), url);
            fila.setOnClickListener(v -> {
                dialogo.dismiss();
                app.alta.rafaga(url, faltan, 1000);
                refrescar();
            });
            lista.addView(fila);
            lista.addView(Tema.divisor(c));
        }
        cancelar.setOnClickListener(v -> dialogo.dismiss());
        if (dialogo.getWindow() != null) {
            dialogo.getWindow().setBackgroundDrawable(
                    new InsetDrawable(Tema.fondo(c, Tema.BLANCO, Tema.RADIO, Tema.BORDE), r));
        }
        dialogo.show();
    }

    /** Fila del diálogo de cámaras: el título en título-sm y la URL en mono-sm; presionada, {@link Tema#AZUL_CLARO}. */
    private static View filaCamara(Context c, String titulo, String url) {
        LinearLayout fila = Tema.columna(c);
        fila.setPadding(Tema.dp(c, Tema.ESP_XS), Tema.dp(c, Tema.ESP_S), Tema.dp(c, Tema.ESP_XS),
                Tema.dp(c, Tema.ESP_S));
        StateListDrawable fondo = new StateListDrawable();
        fondo.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(Tema.AZUL_CLARO));
        fondo.addState(new int[] {}, new ColorDrawable(0x00000000));
        fila.setBackground(fondo);
        fila.setClickable(true);
        fila.setFocusable(true);
        fila.addView(Tema.texto(c, titulo, Tema.Estilo.TITULO_SM, Tema.TEXTO));
        fila.addView(Tema.texto(c, url, Tema.Estilo.MONO_SM, Tema.GRIS), Tema.ancho(c, Tema.ESP_XS));
        return fila;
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
        int lado = Tema.dp(c, LADO_FOTO);
        for (int i = 0; i < fotos.size(); i++) {
            File f = fotos.get(i);
            int numero = i + 1;
            boolean rechazada = numero == senalada;
            FrameLayout marco = new FrameLayout(c);
            ImageView v = new ImageView(c);
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.setBackground(Tema.fondo(c, Tema.GRIS_CLARO, Tema.RADIO));
            v.setClipToOutline(true);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 4; // las fotos miden como mucho 640 px
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            v.setImageBitmap(b);
            v.setContentDescription("Foto " + numero);
            marco.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            GradientDrawable borde = new GradientDrawable();
            borde.setCornerRadius(Tema.dp(c, Tema.RADIO));
            borde.setStroke(Tema.dp(c, rechazada ? 3 : 1), rechazada ? Tema.ROJO : Tema.BORDE);
            marco.setForeground(borde);
            TextView insignia = Tema.insignia(c, String.valueOf(numero), rechazada ? Tema.ROJO : Tema.TEXTO,
                    Tema.BLANCO);
            Tema.negrita(insignia, true);
            FrameLayout.LayoutParams pi = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            pi.leftMargin = pi.topMargin = Tema.dp(c, Tema.ESP_XS);
            marco.addView(insignia, pi);
            marco.setOnClickListener(x -> new AlertDialog.Builder(c).setMessage("¿Quitar la foto " + numero + "?")
                    .setPositiveButton("Quitar", (d, w) -> {
                        app.alta.quitar(f);
                        refrescar();
                    })
                    .setNegativeButton("Cancelar", null).show());
            tira.addView(marco, celda(c, lado));
        }
        // Huecos punteados hasta el mínimo.
        for (int numero = fotos.size() + 1; numero <= ClienteAlta.MIN_FOTOS; numero++) {
            TextView hueco = Tema.texto(c, String.valueOf(numero), Tema.Estilo.ETIQUETA_MD, Tema.GRIS);
            hueco.setGravity(Gravity.CENTER);
            GradientDrawable g = Tema.fondo(c, Tema.GRIS_CLARO, Tema.RADIO);
            g.setStroke(Tema.dp(c, 2), Tema.BORDE, Tema.dp(c, 6), Tema.dp(c, 4));
            hueco.setBackground(g);
            hueco.setContentDescription("Falta la foto " + numero);
            tira.addView(hueco, celda(c, lado));
        }
    }

    private static LinearLayout.LayoutParams celda(Context c, int lado) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(lado, lado);
        p.rightMargin = Tema.dp(c, Tema.ESP_S);
        return p;
    }
}
