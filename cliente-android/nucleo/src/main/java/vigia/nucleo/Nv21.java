package vigia.nucleo;

import java.nio.Buffer;
import java.nio.ByteBuffer;

/**
 * Las cuentas de la cámara del celular sobre los píxeles, separadas de las clases de Android para probarlas en la JVM:
 * pasar los tres planos de una imagen {@code YUV_420_888} de Camera2 a NV21 (lo que comprime
 * {@code android.graphics.YuvImage}), girar NV21 de 90 en 90 grados, cuánto girar para que la imagen salga derecha y
 * qué tamaño de captura pedir. Sin estado.
 *
 * <p>NV21: el plano Y compacto ({@code ancho·alto} bytes, fila tras fila) y después una muestra V y una U intercaladas,
 * V primero, por cada bloque de 2×2 píxeles ({@code ancho·alto/2} bytes más). Ancho y alto tienen que ser pares.
 */
public final class Nv21 {
    private Nv21() {}

    /** Bytes de una imagen NV21 de {@code ancho×alto}. */
    public static int bytes(int ancho, int alto) {
        return ancho * alto * 3 / 2;
    }

    /**
     * Copia una imagen {@code YUV_420_888} a NV21. Cada plano llega con su paso entre filas ({@code rowStride}) y entre
     * píxeles de una fila ({@code pixelStride}); no se supone que vengan compactos ni que U y V compartan memoria. Lee
     * cada plano desde su posición actual, sin moverla. La última fila de un plano puede venir sin el relleno del final.
     *
     * @param y plano de luminancia, {@code ancho×alto} muestras
     * @param u plano Cb, {@code (ancho/2)×(alto/2)} muestras
     * @param v plano Cr, {@code (ancho/2)×(alto/2)} muestras
     * @param destino se reutiliza si mide {@link #bytes}; si no (o si es {@code null}), se crea otro
     * @return la imagen en NV21
     * @throws IllegalArgumentException si las medidas son impares o algún plano es más corto de lo que dicen sus pasos
     */
    public static byte[] desdePlanos(int ancho, int alto, ByteBuffer y, int filaY, int pasoY, ByteBuffer u, int filaU,
            int pasoU, ByteBuffer v, int filaV, int pasoV, byte[] destino) {
        medidas(ancho, alto);
        int ac = ancho / 2;
        int hc = alto / 2;
        revisar(y, filaY, pasoY, ancho, alto, "Y");
        revisar(u, filaU, pasoU, ac, hc, "U");
        revisar(v, filaV, pasoV, ac, hc, "V");
        int n = bytes(ancho, alto);
        if (destino == null || destino.length != n) destino = new byte[n];

        ByteBuffer py = y.duplicate();
        if (pasoY == 1) {
            for (int r = 0; r < alto; r++) {
                ((Buffer) py).position(y.position() + r * filaY);
                py.get(destino, r * ancho, ancho);
            }
        } else {
            byte[] fila = new byte[(ancho - 1) * pasoY + 1];
            for (int r = 0; r < alto; r++) {
                ((Buffer) py).position(y.position() + r * filaY);
                py.get(fila, 0, fila.length);
                for (int c = 0; c < ancho; c++) destino[r * ancho + c] = fila[c * pasoY];
            }
        }

        ByteBuffer pu = u.duplicate();
        ByteBuffer pv = v.duplicate();
        byte[] filaU8 = new byte[(ac - 1) * pasoU + 1];
        byte[] filaV8 = new byte[(ac - 1) * pasoV + 1];
        int o = ancho * alto;
        for (int r = 0; r < hc; r++) {
            ((Buffer) pu).position(u.position() + r * filaU);
            pu.get(filaU8, 0, filaU8.length);
            ((Buffer) pv).position(v.position() + r * filaV);
            pv.get(filaV8, 0, filaV8.length);
            for (int c = 0; c < ac; c++) {
                destino[o++] = filaV8[c * pasoV];
                destino[o++] = filaU8[c * pasoU];
            }
        }
        return destino;
    }

    /**
     * Gira una imagen NV21 en sentido horario. Con 90 o 270 grados el resultado mide {@code alto×ancho}.
     *
     * @param grados múltiplo de 90 (se acepta negativo o mayor que 360)
     * @param destino se reutiliza si mide {@link #bytes}; si no (o si es {@code null}), se crea otro. No puede ser el
     *     mismo arreglo que {@code nv21}.
     * @return la imagen girada
     */
    public static byte[] girar(byte[] nv21, int ancho, int alto, int grados, byte[] destino) {
        medidas(ancho, alto);
        int g = normalizar(grados);
        int n = bytes(ancho, alto);
        if (nv21.length < n) throw new IllegalArgumentException("la imagen NV21 mide " + nv21.length + " bytes y "
                + ancho + "×" + alto + " necesita " + n);
        if (destino == null || destino.length != n) destino = new byte[n];
        if (destino == nv21) throw new IllegalArgumentException("el destino no puede ser la misma imagen");
        if (g == 0) {
            System.arraycopy(nv21, 0, destino, 0, n);
            return destino;
        }
        rejilla(nv21, 0, ancho, alto, 1, destino, g);
        rejilla(nv21, ancho * alto, ancho / 2, alto / 2, 2, destino, g);
        return destino;
    }

    /**
     * Gira una rejilla de {@code w×h} elementos de {@code tam} bytes que empieza en {@code desde}. El índice de destino
     * de cada elemento es lineal en su columna y su fila: {@code a + x·dx + y·dy} (en elementos).
     */
    private static void rejilla(byte[] o, int desde, int w, int h, int tam, byte[] d, int g) {
        int a;
        int dx;
        int dy;
        if (g == 90) { // (x, y) va a (h-1-y, x) en una rejilla de h de ancho
            a = h - 1;
            dx = h;
            dy = -1;
        } else if (g == 180) { // (x, y) va a (w-1-x, h-1-y)
            a = w * h - 1;
            dx = -1;
            dy = -w;
        } else { // 270: (x, y) va a (y, w-1-x) en una rejilla de h de ancho
            a = (w - 1) * h;
            dx = -h;
            dy = 1;
        }
        int origen = desde;
        for (int y = 0; y < h; y++) {
            int fila = a + y * dy;
            for (int x = 0; x < w; x++) {
                int destino = desde + (fila + x * dx) * tam;
                for (int k = 0; k < tam; k++) d[destino + k] = o[origen++];
            }
        }
    }

    /**
     * Grados a girar en sentido horario la imagen del sensor para que salga derecha, como {@code JPEG_ORIENTATION} en
     * la documentación de Camera2. La cámara frontal no se espeja: la imagen queda como la ve la cámara, que es lo que
     * necesita el detector de rostros.
     *
     * @param orientacionSensor {@code SENSOR_ORIENTATION}: lo que hay que girar la imagen del sensor para verla derecha
     *     con el celular en su posición natural
     * @param rotacionPantalla {@code Display.getRotation()} en grados: lo que se giran los gráficos, al revés del giro
     *     físico del celular
     */
    public static int giro(int orientacionSensor, int rotacionPantalla, boolean frontal) {
        int s = normalizar(orientacionSensor);
        int p = normalizar(rotacionPantalla);
        // El celular girado p grados en contra del reloj: la trasera lo resta y la frontal, que mira al otro lado, lo suma.
        return frontal ? (s + p) % 360 : (s - p + 360) % 360;
    }

    /**
     * El tamaño de captura entre los que ofrece la cámara: el de mayor área con ambos lados dentro del límite, prefiriendo
     * los de proporción 4:3; si ninguno cabe, el de menor área. Los tamaños van en la orientación del sensor (apaisados).
     *
     * @return el índice elegido, o -1 si no hay ninguno
     */
    public static int tamano(int[] anchos, int[] altos, int anchoMax, int altoMax) {
        int mejor = -1;
        int mejor43 = -1;
        int menor = -1;
        for (int i = 0; i < anchos.length; i++) {
            long area = (long) anchos[i] * altos[i];
            if (menor < 0 || area < (long) anchos[menor] * altos[menor]) menor = i;
            if (anchos[i] > anchoMax || altos[i] > altoMax) continue;
            if (mejor < 0 || area > (long) anchos[mejor] * altos[mejor]) mejor = i;
            if ((long) anchos[i] * 3 == (long) altos[i] * 4
                    && (mejor43 < 0 || area > (long) anchos[mejor43] * altos[mejor43])) {
                mejor43 = i;
            }
        }
        if (mejor43 >= 0) return mejor43;
        return mejor >= 0 ? mejor : menor;
    }

    private static int normalizar(int grados) {
        if (grados % 90 != 0) throw new IllegalArgumentException("giro de " + grados + " grados: debe ser múltiplo de 90");
        return (grados % 360 + 360) % 360;
    }

    private static void medidas(int ancho, int alto) {
        if (ancho < 2 || alto < 2 || ancho % 2 != 0 || alto % 2 != 0) {
            throw new IllegalArgumentException("NV21 necesita ancho y alto pares: " + ancho + "×" + alto);
        }
    }

    private static void revisar(ByteBuffer b, int fila, int paso, int ancho, int alto, String plano) {
        if (paso < 1 || fila < (ancho - 1) * paso + 1) {
            throw new IllegalArgumentException("plano " + plano + ": pasos imposibles (fila " + fila + ", píxel " + paso
                    + ") para " + ancho + " muestras por fila");
        }
        long necesita = (long) (alto - 1) * fila + (long) (ancho - 1) * paso + 1;
        if (b.remaining() < necesita) {
            throw new IllegalArgumentException("plano " + plano + ": tiene " + b.remaining() + " bytes y necesita "
                    + necesita);
        }
    }
}
