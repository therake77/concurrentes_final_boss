package vigia.nucleo;

/** Las cuentas sobre imágenes, separadas de las clases de Android para probarlas en la JVM. Sin estado. */
public final class Imagenes {
    private Imagenes() {}

    /** Lado mayor de una foto de alta (interfaces.md §2.4). */
    public static final int LADO_MAXIMO = 640;
    /** Tamaño máximo de un blob del almacén. */
    public static final int MAX_BYTES = 262_144;

    /** La orientación EXIF (1 a 8) pide reflejar en horizontal antes de girar. */
    public static boolean espejo(int exif) {
        return exif == 2 || exif == 4 || exif == 5 || exif == 7;
    }

    /** Grados a girar en sentido horario, después del reflejo. */
    public static int giro(int exif) {
        switch (exif) {
            case 3:
            case 4: return 180;
            case 6:
            case 7: return 90;
            case 5:
            case 8: return 270;
            default: return 0;
        }
    }

    /** {@code inSampleSize}: la mayor potencia de 2 que no deja el lado mayor por debajo de {@code ladoMax}. */
    public static int muestreo(int ancho, int alto, int ladoMax) {
        int s = 1;
        while (Math.max(ancho, alto) / (s * 2) >= ladoMax) s *= 2;
        return s;
    }

    /** {@code {ancho, alto}} para que el lado mayor no pase de {@code ladoMax}, sin agrandar. */
    public static int[] reducir(int ancho, int alto, int ladoMax) {
        int mayor = Math.max(ancho, alto);
        if (mayor <= ladoMax) return new int[] {ancho, alto};
        double f = (double) ladoMax / mayor;
        return new int[] {Math.max(1, (int) Math.round(ancho * f)), Math.max(1, (int) Math.round(alto * f))};
    }

    public interface Compresor {
        /** El JPEG con esa calidad (0 a 100), con los lados multiplicados por {@code escala}. */
        byte[] comprimir(int calidad, double escala);
    }

    /** Baja la calidad y, si no basta, el tamaño, hasta que el JPEG quepa en {@code maxBytes}. */
    public static byte[] comprimirHasta(Compresor c, int maxBytes) {
        int[] calidades = {92, 85, 75, 65, 55};
        for (double escala = 1.0; escala > 0.2; escala *= 0.8) {
            for (int calidad : calidades) {
                byte[] r = c.comprimir(calidad, escala);
                if (r.length <= maxBytes) return r;
            }
        }
        throw new IllegalStateException("la foto no se pudo comprimir a " + maxBytes + " bytes");
    }

    /**
     * Región de la miniatura de un rostro: un cuadrado centrado en la caja, de lado 1,2 veces el mayor de sus lados,
     * metido dentro del frame. Devuelve {@code {izquierda, arriba, ancho, alto}}.
     */
    public static int[] recorteRostro(int anchoFrame, int altoFrame, int x, int y, int ancho, int alto) {
        int lado = (int) Math.round(1.2 * Math.max(ancho, alto));
        lado = Math.max(1, Math.min(lado, Math.min(anchoFrame, altoFrame)));
        int izquierda = x + ancho / 2 - lado / 2;
        int arriba = y + alto / 2 - lado / 2;
        izquierda = Math.max(0, Math.min(izquierda, anchoFrame - lado));
        arriba = Math.max(0, Math.min(arriba, altoFrame - lado));
        return new int[] {izquierda, arriba, lado, lado};
    }
}
