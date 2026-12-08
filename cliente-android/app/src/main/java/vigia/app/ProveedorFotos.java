package vigia.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/**
 * Presta a la app de cámara un archivo de la carpeta privada para que escriba la foto. No está exportado: solo entra
 * quien recibe el permiso en el intent. Reemplaza al {@code FileProvider} de AndroidX.
 */
public final class ProveedorFotos extends ContentProvider {
    private static final String NOMBRE_VALIDO = "captura-[0-9]+\\.jpg";

    static File archivo(Context c, String nombre) {
        File carpeta = new File(c.getCacheDir(), "camara");
        //noinspection ResultOfMethodCallIgnored
        carpeta.mkdirs();
        return new File(carpeta, nombre);
    }

    static Uri uri(Context c, String nombre) {
        return new Uri.Builder().scheme("content").authority(c.getPackageName() + ".fotos").appendPath(nombre).build();
    }

    private File pedido(Uri uri) throws FileNotFoundException {
        String n = uri.getLastPathSegment();
        if (n == null || !n.matches(NOMBRE_VALIDO)) throw new FileNotFoundException("no es una captura");
        return archivo(getContext(), n);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String modo) throws FileNotFoundException {
        return ParcelFileDescriptor.open(pedido(uri), ParcelFileDescriptor.parseMode(modo));
    }

    @Override
    public String getType(Uri uri) {
        return "image/jpeg";
    }

    @Override
    public Cursor query(Uri uri, String[] columnas, String seleccion, String[] args, String orden) {
        MatrixCursor c = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            File f = pedido(uri);
            c.addRow(new Object[] {f.getName(), f.length()});
        } catch (FileNotFoundException e) {
            // cursor vacío
        }
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) {
        return null;
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        return 0;
    }
}
