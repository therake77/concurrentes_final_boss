package vigia.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import vigia.nucleo.Fila;

/**
 * La única actividad: cinco pestañas (vigilante, registros, alta, cámara y ajustes) y la vista ampliada de una
 * detección.
 *
 * <p>Nada de red aquí: cada 250 ms, mientras está a la vista, la pantalla activa lee copias del estado que mantienen los
 * hilos de {@link AplicacionVigia}.
 *
 * <p>El permiso {@code CAMERA} se pide al usarlo: para servir la cámara (pestaña «Cámara») y para «Tomar foto» del
 * alta, porque una app que declara el permiso sin tenerlo concedido no puede lanzar la cámara del sistema.
 */
public final class PrincipalActivity extends Activity implements PantallaAlta.Fuentes, PantallaCamara.Acciones {
    private static final int PEDIR_CAMARA = 1;
    private static final int PEDIR_FOTOS = 2;
    private static final int PERMISO_FOTO = 3;
    private static final int PERMISO_SERVIR = 4;
    private static final int PERIODO_MS = 250;
    private static final String[] PESTANAS = {"Detecciones", "Ocurrencias", "Personas", "Cámara", "Ajustes"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final View[] pantallas = new View[PESTANAS.length];
    private static final int[] ICONOS = {R.drawable.ic_visibility, R.drawable.ic_edit_note, R.drawable.ic_person_add,
        R.drawable.ic_videocam, R.drawable.ic_settings};
    private final ImageView[] iconos = new ImageView[PESTANAS.length];
    private final TextView[] etiquetas = new TextView[PESTANAS.length];
    private AplicacionVigia app;
    private FrameLayout contenido;
    private View detalle;
    private int activa;
    private String capturaPendiente;
    private boolean encendida;
    private final Runnable latido = new Runnable() {
        @Override
        public void run() {
            mantenerEncendida();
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
        raiz.setBackgroundColor(Tema.BLANCO);
        contenido = new FrameLayout(this);
        // Sin esto, el primer campo de texto toma el foco y abre el teclado al cambiar de pestaña.
        contenido.setFocusableInTouchMode(true);
        raiz.addView(contenido, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        raiz.addView(Tema.divisor(this));
        LinearLayout barra = Tema.fila(this);
        barra.setBackgroundColor(Tema.BLANCO);
        for (int i = 0; i < PESTANAS.length; i++) {
            barra.addView(pestana(i), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        raiz.addView(barra, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Tema.dp(this, Tema.ALTO_BARRA)));
        pintarBarraDeEstado();
        setContentView(raiz);
        crearPantallas();
        mostrar(activa);
    }

    /** La barra del sistema en azul oscuro, sobre la cabecera azul (targetSdk 34: sin pantalla de borde a borde). */
    @SuppressWarnings("deprecation")
    private void pintarBarraDeEstado() {
        getWindow().setStatusBarColor(Tema.AZUL_OSCURO);
    }

    /** Una pestaña de la barra inferior: ícono de 20 dp y etiqueta-sm debajo. */
    private View pestana(int n) {
        LinearLayout p = Tema.columna(this);
        p.setGravity(Gravity.CENTER);
        p.setClickable(true);
        p.setFocusable(true);
        p.setBackground(new RippleDrawable(ColorStateList.valueOf(Tema.AZUL_CLARO), null,
                new ColorDrawable(Tema.BLANCO)));
        p.setOnClickListener(v -> mostrar(n));
        ImageView icono = Tema.icono(this, ICONOS[n], Tema.GRIS);
        p.addView(icono);
        TextView etiqueta = new TextView(this);
        etiqueta.setText(PESTANAS[n]);
        etiqueta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        etiqueta.setGravity(Gravity.CENTER);
        etiqueta.setIncludeFontPadding(false);
        // Cinco en 360 dp tocan a 72 dp cada una: una línea, y la letra se achica si no cabe (p. ej. con letra grande
        // en la accesibilidad). El autoajuste necesita un alto fijo.
        etiqueta.setMaxLines(1);
        etiqueta.setPadding(Tema.dp(this, 2), 0, Tema.dp(this, 2), 0);
        etiqueta.setAutoSizeTextTypeUniformWithConfiguration(9, 12, 1, TypedValue.COMPLEX_UNIT_SP);
        LinearLayout.LayoutParams pe = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Tema.dp(this, 16));
        pe.topMargin = Tema.dp(this, Tema.ESP_XS);
        p.addView(etiqueta, pe);
        iconos[n] = icono;
        etiquetas[n] = etiqueta;
        return p;
    }

    private void crearPantallas() {
        pantallas[0] = new PantallaVigilante(this, app, this::abrir);
        pantallas[1] = new PantallaRegistros(this, app);
        pantallas[2] = new PantallaAlta(this, app, this);
        pantallas[3] = new PantallaCamara(this, app, this);
        pantallas[4] = new PantallaAjustes(this, app, () -> {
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
        for (int i = 0; i < etiquetas.length; i++) {
            boolean si = i == n;
            etiquetas[i].setTextColor(si ? Tema.AZUL : Tema.GRIS);
            Tema.negrita(etiquetas[i], si);
            iconos[i].setImageTintList(ColorStateList.valueOf(si ? Tema.AZUL : Tema.GRIS));
            ((View) iconos[i].getParent()).setSelected(si);
        }
        mantenerEncendida();
        ((Pantalla) pantallas[n]).refrescar();
    }

    /** La pantalla queda encendida en el vigilante y, mientras el celular sirve su cámara, en cualquier pestaña. */
    private void mantenerEncendida() {
        boolean quiere = activa == 0 || app.camara.activa();
        if (quiere == encendida) return;
        encendida = quiere;
        if (quiere) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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
        // Si estaba sirviendo y Android cortó la cámara mientras la app no se veía.
        app.camara.reabrirSiSeCorto();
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
        // Al salir de la app se corta la sesión (al volver sigue desde el último índice recibido) y se deja de servir
        // la cámara.
        if (isFinishing()) {
            app.detenerSesion();
            app.camara.detener("se cerró la app");
        }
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
        // La app declara CAMERA (para servir la cámara): sin concederlo, ACTION_IMAGE_CAPTURE lanza SecurityException.
        if (!conPermisoDeCamara(PERMISO_FOTO)) return;
        capturaPendiente = "captura-" + System.currentTimeMillis() + ".jpg";
        Uri destino = ProveedorFotos.uri(this, capturaPendiente);
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        i.putExtra(MediaStore.EXTRA_OUTPUT, destino);
        i.setClipData(ClipData.newRawUri("foto", destino));
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, PEDIR_CAMARA);
        } catch (ActivityNotFoundException e) {
            capturaPendiente = null;
            Toast.makeText(this, "No hay una app de cámara disponible. Usa «Elegir de archivos».", Toast.LENGTH_LONG)
                    .show();
        } catch (SecurityException e) {
            capturaPendiente = null;
            Toast.makeText(this, "No se pudo abrir la cámara (" + e.getMessage() + "). Usa «Elegir de archivos».",
                    Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------ cámara IP y permiso de cámara

    @Override
    public void iniciarCamara() {
        if (conPermisoDeCamara(PERMISO_SERVIR)) app.camara.iniciar();
    }

    /** {@code true} si ya está concedido; si no, lo pide y la respuesta llega a {@link #onRequestPermissionsResult}. */
    private boolean conPermisoDeCamara(int pedido) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return true;
        requestPermissions(new String[] {Manifest.permission.CAMERA}, pedido);
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int pedido, String[] permisos, int[] resultados) {
        super.onRequestPermissionsResult(pedido, permisos, resultados);
        if (pedido != PERMISO_FOTO && pedido != PERMISO_SERVIR) return;
        if (resultados.length == 0) return; // se interrumpió el diálogo: como si cancelara
        if (resultados[0] == PackageManager.PERMISSION_GRANTED) {
            if (pedido == PERMISO_FOTO) tomarFoto();
            else app.camara.iniciar();
        } else {
            String m = pedido == PERMISO_FOTO
                    ? "Sin el permiso de cámara no se pueden tomar fotos desde la app. Puedes usar «Elegir de archivos»."
                    : "Sin el permiso de cámara el celular no puede servir como cámara IP.";
            // Denegado con «no volver a preguntar»: el diálogo ya no aparecerá.
            if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                m += "\n\nPara darlo: Ajustes del sistema › Apps › Vigía › Permisos › Cámara.";
            }
            new AlertDialog.Builder(this).setTitle("Permiso de cámara").setMessage(m)
                    .setPositiveButton("Entendido", null).show();
        }
        ((Pantalla) pantallas[activa]).refrescar();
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
