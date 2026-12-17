package vigia;

import java.nio.ByteBuffer;
import vigia.nucleo.Nv21;

/** La cámara del celular: planos YUV_420_888 a NV21, giros de NV21, cuánto girar y qué tamaño pedir. */
final class PruebasNv21 {
    private PruebasNv21() {}

    /** Relleno de fila: si aparece en el resultado, se leyó fuera de la imagen. */
    private static final int R = 0xEE;

    private static byte[] b(int... v) {
        byte[] r = new byte[v.length];
        for (int i = 0; i < v.length; i++) r[i] = (byte) v[i];
        return r;
    }

    /** NV21 de 4×2: Y del 0 al 7 fila tras fila; dos pares VU, (100, 101) a la izquierda y (102, 103) a la derecha. */
    private static final byte[] CUATRO_POR_DOS = b(0, 1, 2, 3, 4, 5, 6, 7, 100, 101, 102, 103);

    /** Imagen NV21 con un valor distinto en cada byte, para seguir cada muestra. */
    private static byte[] numerada(int ancho, int alto) {
        byte[] r = new byte[Nv21.bytes(ancho, alto)];
        for (int i = 0; i < r.length; i++) r[i] = (byte) i;
        return r;
    }

    /** Giro de referencia, muestra por muestra con coordenadas: (x, y) de la imagen girada sale de la original. */
    private static byte[] referencia(byte[] o, int w, int h, int g) {
        boolean cambia = g % 180 != 0;
        int w2 = cambia ? h : w;
        int h2 = cambia ? w : h;
        byte[] d = new byte[o.length];
        for (int y = 0; y < h2; y++) {
            for (int x = 0; x < w2; x++) {
                int[] s = fuente(x, y, w, h, g);
                d[y * w2 + x] = o[s[1] * w + s[0]];
            }
        }
        for (int y = 0; y < h2 / 2; y++) {
            for (int x = 0; x < w2 / 2; x++) {
                int[] s = fuente(x, y, w / 2, h / 2, g);
                int desde = w * h + s[1] * w + 2 * s[0];
                int hacia = w2 * h2 + y * w2 + 2 * x;
                d[hacia] = o[desde];
                d[hacia + 1] = o[desde + 1];
            }
        }
        return d;
    }

    /** Coordenada de la imagen original (w×h) que queda en (x, y) tras girarla g grados en sentido horario. */
    private static int[] fuente(int x, int y, int w, int h, int g) {
        switch (g) {
            case 90: return new int[] {y, h - 1 - x};
            case 180: return new int[] {w - 1 - x, h - 1 - y};
            case 270: return new int[] {w - 1 - y, x};
            default: return new int[] {x, y};
        }
    }

    static void correr() {
        T.caso("girar NV21 de 4×2 en 0, 90, 180 y 270 grados", () -> {
            T.igual(CUATRO_POR_DOS, Nv21.girar(CUATRO_POR_DOS, 4, 2, 0, null), "0 grados: copia");
            // 0 1 2 3      4 0      La columna izquierda, leída de abajo arriba, queda arriba.
            // 4 5 6 7  ->  5 1      Los pares de color: el izquierdo arriba.
            //              6 2
            //              7 3
            T.igual(b(4, 0, 5, 1, 6, 2, 7, 3, 100, 101, 102, 103), Nv21.girar(CUATRO_POR_DOS, 4, 2, 90, null),
                    "90 grados");
            T.igual(b(7, 6, 5, 4, 3, 2, 1, 0, 102, 103, 100, 101), Nv21.girar(CUATRO_POR_DOS, 4, 2, 180, null),
                    "180 grados");
            // 0 1 2 3      3 7
            // 4 5 6 7  ->  2 6      El par derecho queda arriba.
            //              1 5
            //              0 4
            T.igual(b(3, 7, 2, 6, 1, 5, 0, 4, 102, 103, 100, 101), Nv21.girar(CUATRO_POR_DOS, 4, 2, 270, null),
                    "270 grados");
            T.igual(Nv21.girar(CUATRO_POR_DOS, 4, 2, 270, null), Nv21.girar(CUATRO_POR_DOS, 4, 2, -90, null),
                    "-90 es 270");
            T.igual(Nv21.girar(CUATRO_POR_DOS, 4, 2, 90, null), Nv21.girar(CUATRO_POR_DOS, 4, 2, 450, null),
                    "450 es 90");
        });

        T.caso("girar NV21 de 6×4 y de 4×6: cada muestra donde debe y los giros se deshacen", () -> {
            int[][] medidas = {{6, 4}, {4, 6}, {8, 2}};
            for (int[] m : medidas) {
                int w = m[0];
                int h = m[1];
                byte[] o = numerada(w, h);
                for (int g : new int[] {0, 90, 180, 270}) {
                    T.igual(referencia(o, w, h, g), Nv21.girar(o, w, h, g, null), w + "×" + h + " a " + g + " grados");
                }
                byte[] g90 = Nv21.girar(o, w, h, 90, null);
                T.igual(o, Nv21.girar(g90, h, w, 270, null), w + "×" + h + ": 90 y luego 270");
                byte[] g180 = Nv21.girar(o, w, h, 180, null);
                T.igual(o, Nv21.girar(g180, w, h, 180, null), w + "×" + h + ": 180 dos veces");
                byte[] x = o;
                for (int i = 0; i < 4; i++) x = Nv21.girar(x, i % 2 == 0 ? w : h, i % 2 == 0 ? h : w, 90, null);
                T.igual(o, x, w + "×" + h + ": cuatro veces 90");
            }
            byte[] destino = new byte[Nv21.bytes(6, 4)];
            T.cierto(Nv21.girar(numerada(6, 4), 6, 4, 90, destino) == destino, "reutiliza el destino del tamaño justo");
        });

        T.caso("planos con pixelStride 1 y rowStride mayor que el ancho (I420 con relleno)", () -> {
            // 4×4: Y con filas de 5 (la última sin relleno), U con filas de 3 y V con filas de 4.
            ByteBuffer y = ByteBuffer.wrap(b(1, 2, 3, 4, R, 5, 6, 7, 8, R, 9, 10, 11, 12, R, 13, 14, 15, 16));
            ByteBuffer u = ByteBuffer.wrap(b(30, 31, R, 32, 33));
            ByteBuffer v = ByteBuffer.wrap(b(40, 41, R, R, 42, 43, R, R));
            byte[] r = Nv21.desdePlanos(4, 4, y, 5, 1, u, 3, 1, v, 4, 1, null);
            T.igual(b(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 40, 30, 41, 31, 42, 32, 43, 33), r,
                    "NV21");
            T.igual(0, y.position(), "no mueve la posición de Y");
            T.igual(0, u.position(), "no mueve la posición de U");
        });

        T.caso("planos con pixelStride 2: U y V intercalados en la misma memoria (NV12), última fila corta", () -> {
            // Memoria de color con filas de 6: U0 V0 U1 V1 R R / U2 V2 U3 V3. Como en Android, el plano U empieza en
            // U0 y el V en V0, y cada uno termina en su última muestra (al U le falta el V3 final).
            byte[] color = b(30, 40, 31, 41, R, R, 32, 42, 33, 43);
            ByteBuffer u = ByteBuffer.wrap(color, 0, 9).slice();
            ByteBuffer v = ByteBuffer.wrap(color, 1, 9).slice();
            ByteBuffer y = ByteBuffer.wrap(b(1, 2, 3, 4, R, R, 5, 6, 7, 8, R, R, 9, 10, 11, 12, R, R, 13, 14, 15, 16));
            byte[] r = Nv21.desdePlanos(4, 4, y, 6, 1, u, 6, 2, v, 6, 2, null);
            T.igual(b(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 40, 30, 41, 31, 42, 32, 43, 33), r,
                    "NV21");
        });

        T.caso("pixelStride 2 en orden V U, buffers directos con posición inicial y Y con pixelStride 2", () -> {
            // 4×2. Delante de los datos hay 3 bytes que no son de la imagen: la lectura empieza en la posición.
            ByteBuffer color = ByteBuffer.allocateDirect(3 + 4);
            color.put(b(R, R, R, 50, 60, 51, 61));
            ByteBuffer v = color.duplicate();
            v.position(3);
            ByteBuffer u = color.duplicate();
            u.position(4);
            ByteBuffer y = ByteBuffer.allocateDirect(2 + 15);
            y.put(b(R, R, 1, R, 2, R, 3, R, 4, R, 5, R, 6, R, 7, R, 8));
            y.position(2);
            byte[] destino = new byte[Nv21.bytes(4, 2)];
            byte[] r = Nv21.desdePlanos(4, 2, y, 8, 2, u, 4, 2, v, 4, 2, destino);
            T.cierto(r == destino, "reutiliza el destino");
            T.igual(b(1, 2, 3, 4, 5, 6, 7, 8, 50, 60, 51, 61), r, "NV21");
            T.igual(3, v.position(), "no mueve la posición de V");
            T.igual(2, y.position(), "no mueve la posición de Y");
        });

        T.caso("una imagen de 640×480 con relleno, convertida y girada, conserva cada muestra", () -> {
            int w = 640;
            int h = 480;
            int filaY = 704;
            int filaC = 704;
            java.util.Random azar = new java.util.Random(7);
            byte[] yy = new byte[filaY * (h - 1) + w];
            byte[] uv = new byte[filaC * (h / 2 - 1) + w];
            azar.nextBytes(yy);
            azar.nextBytes(uv);
            byte[] nv21 = Nv21.desdePlanos(w, h, ByteBuffer.wrap(yy), filaY, 1,
                    ByteBuffer.wrap(uv, 0, uv.length - 1).slice(), filaC, 2,
                    ByteBuffer.wrap(uv, 1, uv.length - 1).slice(), filaC, 2, null);
            for (int r = 0; r < h; r += 97) {
                for (int c = 0; c < w; c += 89) T.igual(yy[r * filaY + c], nv21[r * w + c], "Y en " + c + "," + r);
            }
            for (int r = 0; r < h / 2; r += 41) {
                for (int c = 0; c < w / 2; c += 37) {
                    T.igual(uv[r * filaC + 2 * c + 1], nv21[w * h + r * w + 2 * c], "V en " + c + "," + r);
                    T.igual(uv[r * filaC + 2 * c], nv21[w * h + r * w + 2 * c + 1], "U en " + c + "," + r);
                }
            }
            T.igual(referencia(nv21, w, h, 90), Nv21.girar(nv21, w, h, 90, null), "90 grados");
            T.igual(referencia(nv21, w, h, 270), Nv21.girar(nv21, w, h, 270, null), "270 grados");
        });

        T.caso("medidas impares, planos cortos y pasos imposibles se rechazan", () -> {
            ByteBuffer mucho = ByteBuffer.allocate(100);
            rechaza("ancho impar", () -> Nv21.desdePlanos(3, 2, mucho, 3, 1, mucho, 2, 1, mucho, 2, 1, null));
            rechaza("alto impar", () -> Nv21.girar(new byte[100], 4, 3, 90, null));
            rechaza("Y corto", () -> Nv21.desdePlanos(4, 2, ByteBuffer.allocate(7), 4, 1, mucho, 2, 1, mucho, 2, 1,
                    null));
            rechaza("U corto con pixelStride 2", () -> Nv21.desdePlanos(4, 4, mucho, 4, 1, ByteBuffer.allocate(6), 4,
                    2, mucho, 4, 2, null));
            rechaza("pixelStride 0", () -> Nv21.desdePlanos(4, 2, mucho, 4, 0, mucho, 2, 1, mucho, 2, 1, null));
            rechaza("rowStride menor que la fila", () -> Nv21.desdePlanos(4, 2, mucho, 3, 1, mucho, 2, 1, mucho, 2, 1,
                    null));
            rechaza("giro de 45 grados", () -> Nv21.girar(CUATRO_POR_DOS, 4, 2, 45, null));
            rechaza("NV21 corto", () -> Nv21.girar(new byte[11], 4, 2, 90, null));
            byte[] mismo = CUATRO_POR_DOS.clone();
            rechaza("girar sobre sí misma", () -> Nv21.girar(mismo, 4, 2, 90, mismo));
        });

        T.caso("cuánto girar: sensor, rotación de la pantalla y cámara trasera o frontal", () -> {
            // Lo típico de un teléfono: trasera a 90 y frontal a 270.
            T.igual(90, Nv21.giro(90, 0, false), "trasera, vertical");
            T.igual(0, Nv21.giro(90, 90, false), "trasera, apaisado con la pantalla girada 90");
            T.igual(270, Nv21.giro(90, 180, false), "trasera, vertical al revés");
            T.igual(180, Nv21.giro(90, 270, false), "trasera, apaisado al otro lado");
            T.igual(270, Nv21.giro(270, 0, true), "frontal, vertical");
            T.igual(0, Nv21.giro(270, 90, true), "frontal, apaisado con la pantalla girada 90");
            T.igual(90, Nv21.giro(270, 180, true), "frontal, vertical al revés");
            T.igual(180, Nv21.giro(270, 270, true), "frontal, apaisado al otro lado");
            // Una tableta con el sensor alineado a su pantalla apaisada.
            T.igual(0, Nv21.giro(0, 0, false), "sensor a 0, sin girar");
            T.igual(270, Nv21.giro(0, 90, false), "sensor a 0, trasera, pantalla a 90");
            T.igual(90, Nv21.giro(0, 90, true), "sensor a 0, frontal, pantalla a 90");
            rechaza("sensor a 45", () -> Nv21.giro(45, 0, false));
        });

        T.caso("tamaño de captura: el mayor dentro de 640×480, prefiriendo 4:3", () -> {
            int[] anchos = {1920, 1280, 800, 720, 640, 640, 352, 320, 176};
            int[] altos = {1080, 720, 600, 480, 480, 360, 288, 240, 144};
            T.igual(4, Nv21.tamano(anchos, altos, 640, 480), "640×480");
            int[] a2 = {1280, 640, 352, 320};
            int[] h2 = {720, 360, 288, 240};
            T.igual(3, Nv21.tamano(a2, h2, 640, 480), "sin 640×480: 320×240 por ser 4:3");
            int[] a3 = {1280, 640, 352};
            int[] h3 = {720, 360, 288};
            T.igual(1, Nv21.tamano(a3, h3, 640, 480), "sin ningún 4:3: el mayor que cabe");
            int[] a4 = {1920, 1280};
            int[] h4 = {1080, 960};
            T.igual(1, Nv21.tamano(a4, h4, 640, 480), "ninguno cabe: el menor");
            T.igual(-1, Nv21.tamano(new int[0], new int[0], 640, 480), "sin tamaños");
        });
    }

    private static void rechaza(String que, T.Caso c) {
        try {
            c.correr();
        } catch (IllegalArgumentException e) {
            return;
        } catch (Exception e) {
            throw new AssertionError(que + ": se esperaba IllegalArgumentException y fue " + e);
        }
        throw new AssertionError(que + ": se esperaba IllegalArgumentException");
    }
}
