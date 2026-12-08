package vigia;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import vigia.nucleo.Plazos;
import vigia.nucleo.SesionVigilante;

/** Utilidades mínimas de prueba, sin bibliotecas. */
final class T {
    private T() {}

    static int casos;
    static int fallos;

    interface Caso {
        void correr() throws Exception;
    }

    static void caso(String nombre, Caso c) {
        casos++;
        long t = System.nanoTime();
        try {
            c.correr();
            System.out.println("  ok    " + nombre + " (" + (System.nanoTime() - t) / 1_000_000 + " ms)");
        } catch (Throwable e) {
            fallos++;
            System.out.println("  FALLA " + nombre + ": " + e);
            e.printStackTrace(System.out);
        }
    }

    static void cierto(boolean condicion, String que) {
        if (!condicion) throw new AssertionError(que);
    }

    static void igual(Object esperado, Object real, String que) {
        if (esperado instanceof byte[] && real instanceof byte[]) {
            if (!Arrays.equals((byte[]) esperado, (byte[]) real)) {
                throw new AssertionError(que + ": bytes distintos\n  esperado " + hex((byte[]) esperado)
                        + "\n  real     " + hex((byte[]) real));
            }
            return;
        }
        if (esperado == null ? real != null : !esperado.equals(real)) {
            throw new AssertionError(que + ": esperado " + esperado + " y fue " + real);
        }
    }

    static void esperar(String que, long plazoMs, BooleanSupplier condicion) throws InterruptedException {
        long fin = System.nanoTime() + plazoMs * 1_000_000;
        while (!condicion.getAsBoolean()) {
            if (System.nanoTime() > fin) throw new AssertionError("venció la espera: " + que);
            Thread.sleep(20);
        }
    }

    static byte[] deHex(String h) {
        byte[] r = new byte[h.length() / 2];
        for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return r;
    }

    static String hex(byte[] b) {
        return vigia.nucleo.Hashes.hex(b);
    }

    /** Plazos cortos para que las pruebas de fallas no tarden. */
    static Plazos plazosCortos() {
        Plazos p = new Plazos();
        p.conexion = 500;
        p.respuesta = 1500;
        p.latido = 150;
        p.silencio = 800;
        p.sondeo = 400;
        p.esperaMinima = 50;
        p.esperaMaxima = 300;
        p.alta = 2000;
        p.sinAvance = 2000;
        return p;
    }

    /** Registra todos los índices que la sesión entrega y los estados por los que pasa. */
    static final class Registro implements SesionVigilante.Escucha {
        final List<Long> indices = new CopyOnWriteArrayList<>();
        final List<String> estados = new CopyOnWriteArrayList<>();

        @Override
        public void entrada(long indice, byte[] entrada) {
            indices.add(indice);
        }

        @Override
        public void estado(SesionVigilante.Estado e) {
            estados.add(e.conectado ? "conectado " + e.idNodo : e.detalle);
        }

        /** Sin huecos ni repeticiones. */
        void contiguos() {
            for (int i = 1; i < indices.size(); i++) {
                if (indices.get(i) != indices.get(i - 1) + 1) {
                    throw new AssertionError("índices no contiguos: " + indices.get(i - 1) + " y luego " + indices.get(i));
                }
            }
        }

        long ultimo() {
            return indices.isEmpty() ? 0 : indices.get(indices.size() - 1);
        }
    }
}
