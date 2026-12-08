package vigia.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import vigia.nucleo.Imagenes;

/**
 * Prepara una foto de alta (interfaces.md §2.4): endereza según la orientación EXIF, reduce a 640 px de lado mayor y
 * comprime en JPEG hasta 262 144 B. Solo APIs del SDK. Se llama fuera del hilo de la interfaz.
 */
final class Fotos {
    private Fotos() {}

    private static final int MAX_ORIGINAL = 40 * 1024 * 1024;

    static byte[] preparar(InputStream origen) throws IOException {
        byte[] datos = leer(origen);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(datos, 0, datos.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new IOException("el archivo no es una imagen que se pueda leer");
        o.inSampleSize = Imagenes.muestreo(o.outWidth, o.outHeight, Imagenes.LADO_MAXIMO);
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeByteArray(datos, 0, datos.length, o);
        if (b == null) throw new IOException("no se pudo decodificar la imagen");

        int[] d = Imagenes.reducir(b.getWidth(), b.getHeight(), Imagenes.LADO_MAXIMO);
        b = Bitmap.createScaledBitmap(b, d[0], d[1], true);

        int orientacion = orientacion(datos);
        Matrix m = new Matrix();
        if (Imagenes.espejo(orientacion)) m.postScale(-1, 1);
        m.postRotate(Imagenes.giro(orientacion));
        if (!m.isIdentity()) b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);

        Bitmap derecha = b;
        // El JPEG que produce compress() no lleva EXIF: los píxeles ya están derechos.
        return Imagenes.comprimirHasta((calidad, escala) -> {
            Bitmap x = escala >= 1.0 ? derecha : Bitmap.createScaledBitmap(derecha,
                    Math.max(1, (int) (derecha.getWidth() * escala)), Math.max(1, (int) (derecha.getHeight() * escala)),
                    true);
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            x.compress(Bitmap.CompressFormat.JPEG, calidad, salida);
            return salida.toByteArray();
        }, Imagenes.MAX_BYTES);
    }

    private static int orientacion(byte[] datos) {
        try {
            return new ExifInterface(new ByteArrayInputStream(datos))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException e) {
            return ExifInterface.ORIENTATION_NORMAL; // sin EXIF legible
        }
    }

    private static byte[] leer(InputStream in) throws IOException {
        if (in == null) throw new IOException("no se pudo abrir la foto");
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] trozo = new byte[64 * 1024];
        int n;
        while ((n = in.read(trozo)) > 0) {
            b.write(trozo, 0, n);
            if (b.size() > MAX_ORIGINAL) throw new IOException("la foto es demasiado grande");
        }
        return b.toByteArray();
    }
}
