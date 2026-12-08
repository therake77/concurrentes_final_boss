package exactitudn;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Escribe un CUBS SINTÉTICO para probar la herramienta: no son caras. Cada identidad es un patrón de
 * píxeles al azar y cada foto es ese patrón más ruido; {@code --ruido} es la razón entre la desviación del
 * ruido y la del patrón (0 = todas las fotos de una identidad iguales).
 *
 * <p>Uso: {@code java -cp build exactitudn.GeneradorSintetico --salida data/sintetico.cubs
 * [--identidades 200] [--fotos 10] [--ruido 1.5] [--semilla 7]}
 */
public final class GeneradorSintetico {
    private GeneradorSintetico() {}

    public static byte[] cubs(int identidades, int fotos, double ruido, long semilla) {
        Random azar = new Random(semilla);
        int[] etiquetas = new int[identidades * fotos];
        List<byte[]> recortes = new ArrayList<>(etiquetas.length);
        int m = 0;
        for (int id = 0; id < identidades; id++) {
            double[] patron = new double[Cable.BYTES_RECORTE];
            for (int j = 0; j < patron.length; j++) patron[j] = azar.nextGaussian();
            for (int f = 0; f < fotos; f++) {
                byte[] r = new byte[Cable.BYTES_RECORTE];
                for (int j = 0; j < r.length; j++) {
                    double x = 128 + 32 * (patron[j] + (ruido > 0 ? ruido * azar.nextGaussian() : 0));
                    r[j] = (byte) Math.max(0, Math.min(255, Math.round(x)));
                }
                etiquetas[m++] = id;
                recortes.add(r);
            }
        }
        return Cubs.codificar(identidades, etiquetas, recortes);
    }

    public static void main(String[] args) throws Exception {
        Path salida = null;
        int identidades = 200;
        int fotos = 10;
        double ruido = 1.5;
        long semilla = 7;
        for (int i = 0; i + 1 < args.length; i += 2) {
            switch (args[i]) {
                case "--salida" -> salida = Path.of(args[i + 1]);
                case "--identidades" -> identidades = Integer.parseInt(args[i + 1]);
                case "--fotos" -> fotos = Integer.parseInt(args[i + 1]);
                case "--ruido" -> ruido = Double.parseDouble(args[i + 1]);
                case "--semilla" -> semilla = Long.parseLong(args[i + 1]);
                default -> throw new IllegalArgumentException("opción desconocida: " + args[i]);
            }
        }
        if (salida == null) throw new IllegalArgumentException("falta --salida");
        Files.createDirectories(salida.toAbsolutePath().getParent());
        Files.write(salida, cubs(identidades, fotos, ruido, semilla));
        System.out.println("CUBS sintético (no son caras): " + identidades + " identidades x " + fotos
                + " fotos, ruido " + ruido + " -> " + salida);
    }
}
