package vigia.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.io.File;
import vigia.nucleo.Fila;

/**
 * La única actividad: cuatro pestañas (vigilante, registros, alta y ajustes) y la vista ampliada de una detección.
 *
 * <p>Nada de red aquí: cada 250 ms, mientras está a la vista, la pantalla activa lee copias del estado que mantienen los
 * hilos de {@link AplicacionVigia}.
 */
public final class PrincipalActivity extends Activity implements PantallaAlta.Fuentes {
    private static final int PEDIR_CAMARA = 1;
    private static final int PEDIR_FOTOS = 2;
    private static final int PERIODO_MS = 250;
    private static final String[] PESTANAS = {"Vigilante", "Registros", "Alta", "Ajustes"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final View[] pantallas = new View[PESTANAS.length];
    private final Button[] botones = new Button[PESTANAS.length];
    private AplicacionVigia app;
    private FrameLayout contenido;
    private View detalle;
    private int activa;
    private String capturaPendiente;
    private final Runnable latido = new Runnable() {
        @Override
        public void run() {
            ((Pantalla) pantallas[activa]).refrescar();
            ui.postDelayed(this, PERIODO_MS);
        }
    };

    @Override
    protected void onCreate(Bundle guardado) {
        super.onCreate(guardado);
        app = (AplicacionVigia) getApplication();
        if (guardado != null) {
            capturaPendiente = guardado.getString("captura");
            activa = guardado.getInt("pestana");
        }
        LinearLayout raiz = Tema.columna(this);
        raiz.setBackgroundColor(0xFFFFFFFF);
        contenido = new FrameLayout(this);
        // Sin esto, el primer campo de texto toma el foco y abre el teclado al cambiar de pestaña.
        contenido.setFocusableInTouchMode(true);
        raiz.addView(contenido, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout barra = Tema.fila(this);
        barra.setBackgroundColor(Tema.GRIS_CLARO);
        for (int i = 0; i < PESTANAS.length; i++) {
            int n = i;
            Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
            b.setText(PESTANAS[i]);
            b.setAllCaps(false);
            b.setTextSize(13);
            b.setMinHeight(Tema.dp(this, 56));
            b.setOnClickListener(v -> mostrar(n));
            botones[i] = b;
            barra.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        raiz.addView(barra, Tema.ancho(this, 0));
        setContentView(raiz);
        crearPantallas();
        mostrar(activa);
    }

    private void crearPantallas() {
        pantallas[0] = new PantallaVigilante(this, app, this::abrir);
        pantallas[1] = new PantallaRegistros(this, app);
        pantallas[2] = new PantallaAlta(this, app, this);
        pantallas[3] = new PantallaAjustes(this, app, () -> {
            // Direcciones nuevas: la tabla empieza de cero.
            pantallas[0] = new PantallaVigilante(this, app, this::abrir);
            mostrar(0);
        });
    }

    private void mostrar(int n) {
        activa = n;
        cerrarDetalle();
        contenido.removeAllViews();
        contenido.addView(pantallas[n]);
        contenido.requestFocus();
        InputMethodManager teclado = getSystemService(InputMethodManager.class);
        teclado.hideSoftInputFromWindow(contenido.getWindowToken(), 0);
        for (int i = 0; i < botones.length; i++) {
            botones[i].setTextColor(i == n ? Tema.AZUL : Tema.GRIS);
            botones[i].setTypeface(i == n ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        // La pantalla del vigilante se deja encendida.
        if (n == 0) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ((Pantalla) pantallas[n]).refrescar();
    }

    private void abrir(Fila f) {
        if (detalle != null) return;
        detalle = new PantallaDetalle(this, app, f, this::cerrarDetalle);
        contenido.addView(detalle);
    }

    private void cerrarDetalle() {
        if (detalle != null) contenido.removeView(detalle);
        detalle = null;
    }

    @Override
    protected void onStart() {
        super.onStart();
        app.iniciarSesion();
        app.miniaturas.alListo(() -> ((PantallaVigilante) pantallas[0]).pintarMiniaturas());
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(latido);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(latido);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        app.miniaturas.alListo(null);
        // Al salir de la app se corta la sesión; al volver sigue desde el último índice recibido.
        if (isFinishing()) app.detenerSesion();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putString("captura", capturaPendiente);
        b.putInt("pestana", activa);
    }

    @Override
    @SuppressWarnings("deprecation")
    @SuppressLint("GestureBackNavigation") // targetSdk 34 sin el aviso predictivo: este método se sigue llamando
    public void onBackPressed() {
        if (detalle != null) cerrarDetalle();
        else if (activa != 0) mostrar(0);
        else super.onBackPressed();
    }

    // ------------------------------------------------------------ fotos del alta

    @Override
    public void tomarFoto() {
        capturaPendiente = "captura-" + System.currentTimeMillis() + ".jpg";
        Uri destino = ProveedorFotos.uri(this, capturaPendiente);
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        i.putExtra(MediaStore.EXTRA_OUTPUT, destino);
        i.setClipData(ClipData.newRawUri("foto", destino));
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, PEDIR_CAMARA);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "No hay una app de cámara disponible. Usa «Elegir de archivos».", Toast.LENGTH_LONG)
                    .show();
        }
    }

    @Override
    public void elegirFotos() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, PEDIR_FOTOS);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No hay un selector de archivos.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int pedido, int resultado, Intent datos) {
        super.onActivityResult(pedido, resultado, datos);
        if (pedido == PEDIR_CAMARA && capturaPendiente != null) {
            File f = ProveedorFotos.archivo(this, capturaPendiente);
            if (resultado == RESULT_OK && f.length() > 0) {
                app.alta.agregar(this, Uri.fromFile(f), () -> {
                    if (!f.delete()) f.deleteOnExit();
                });
            } else if (!f.delete()) {
                f.deleteOnExit();
            }
            capturaPendiente = null;
        } else if (pedido == PEDIR_FOTOS && resultado == RESULT_OK && datos != null) {
            ClipData varias = datos.getClipData();
            if (varias != null) {
                for (int i = 0; i < varias.getItemCount(); i++) {
                    app.alta.agregar(this, varias.getItemAt(i).getUri(), null);
                }
            } else if (datos.getData() != null) {
                app.alta.agregar(this, datos.getData(), null);
            }
        }
        if (pantallas[activa] != null) ((Pantalla) pantallas[activa]).refrescar();
    }
}
