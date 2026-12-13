package vigia.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import vigia.nucleo.Entradas;
import vigia.nucleo.Fila;

/** El frame completo con la caja del rostro marcada. Un toque alterna entre verlo entero y acercarse a la cara. */
@SuppressLint("ViewConstructor")
final class VistaFrame extends View {
    private static final float ACERCAMIENTO = 2.5f;

    private final Fila fila;
    private final Paint imagen = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint marca = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint otras = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint letra = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fondoLetra = new Paint();
    private Bitmap frame;
    private boolean cerca;

    VistaFrame(Context c, Fila fila) {
        super(c);
        this.fila = fila;
        marca.setStyle(Paint.Style.STROKE);
        marca.setStrokeWidth(Tema.dp(c, 3));
        marca.setColor(0xFF39FF14);
        otras.setStyle(Paint.Style.STROKE);
        otras.setStrokeWidth(Tema.dp(c, 1));
        otras.setColor(0x99FFFFFF);
        letra.setTextSize(Tema.dp(c, 16));
        letra.setColor(0xFF000000);
        fondoLetra.setColor(0xFF39FF14);
        setBackgroundColor(0xFF000000);
        setContentDescription("Frame con el rostro de " + fila.nombre() + " marcado");
        setOnClickListener(v -> {
            cerca = !cerca;
            invalidate();
        });
    }

    void mostrar(Bitmap b) {
        frame = b;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas lienzo) {
        super.onDraw(lienzo);
        if (frame == null) return;
        float ajuste = Math.min((float) getWidth() / frame.getWidth(), (float) getHeight() / frame.getHeight());
        float escala = cerca ? ajuste * ACERCAMIENTO : ajuste;
        Entradas.Caja c = fila.caja();
        // Centrado en la imagen o, al acercar, en la cara sin dejar bordes vacíos de más.
        float x = centrar(getWidth(), frame.getWidth() * escala, (c.x + c.ancho / 2f) * escala);
        float y = centrar(getHeight(), frame.getHeight() * escala, (c.y + c.alto / 2f) * escala);
        RectF destino = new RectF(x, y, x + frame.getWidth() * escala, y + frame.getHeight() * escala);
        lienzo.drawBitmap(frame, null, destino, imagen);
        for (int i = 0; i < fila.deteccion.cajas.length; i++) {
            if (i != fila.numeroCaja) lienzo.drawRect(rect(fila.deteccion.cajas[i], x, y, escala), otras);
        }
        RectF r = rect(c, x, y, escala);
        lienzo.drawRect(r, marca);
        String nombre = fila.nombre();
        float alto = letra.getTextSize() * 1.3f;
        float arriba = r.top - alto >= 0 ? r.top - alto : r.bottom;
        lienzo.drawRect(r.left, arriba, r.left + letra.measureText(nombre) + alto / 2, arriba + alto, fondoLetra);
        lienzo.drawText(nombre, r.left + alto / 4, arriba + letra.getTextSize(), letra);
    }

    private float centrar(float vista, float dibujo, float foco) {
        if (dibujo <= vista) return (vista - dibujo) / 2;
        return Math.max(vista - dibujo, Math.min(0, vista / 2 - foco));
    }

    private static RectF rect(Entradas.Caja c, float x, float y, float escala) {
        return new RectF(x + c.x * escala, y + c.y * escala, x + (c.x + c.ancho) * escala,
                y + (c.y + c.alto) * escala);
    }
}
