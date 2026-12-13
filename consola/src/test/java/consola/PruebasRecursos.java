package consola;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/** Análisis de las salidas de {@code tasklist} y de {@code /proc/<pid>/status} (privado del agente: por reflexión). */
final class PruebasRecursos {
    private PruebasRecursos() {}

    static Object invocar(String nombre, Class<?>[] tipos, Object... args) throws Exception {
        Class<?> c = Class.forName("consola.agente.MedidorRecursos");
        Method m = c.getDeclaredMethod(nombre, tipos);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    static void correr() {
        System.out.println("recursos");
        T.prueba("tasklist: fila CSV con separador de miles", () -> {
            long[] f = (long[]) invocar("filaTasklist", new Class<?>[] {String.class},
                    "\"java.exe\",\"12345\",\"Console\",\"1\",\"123,456 K\"");
            T.igual(12345L, f[0], "pid");
            T.igual(123456L, f[1], "kB");
            long[] g = (long[]) invocar("filaTasklist", new Class<?>[] {String.class}, "\"a.exe\",\"7\",\"Services\",\"0\",\"9.876 KB\"");
            T.igual(9876L, g[1], "con punto de miles");
            T.verdad(invocar("filaTasklist", new Class<?>[] {String.class}, "INFO: no hay tareas") == null, "línea que no es fila");
        });
        T.prueba("/proc/<pid>/status: VmRSS", () -> {
            Path f = Files.createTempFile("status", ".txt");
            Files.writeString(f, "Name:\tjava\nVmPeak:\t  900000 kB\nVmRSS:\t   51234 kB\nThreads:\t3\n");
            T.igual(51234L, invocar("vmRssLinux", new Class<?>[] {Path.class}, f), "kB");
            T.igual(-1L, invocar("vmRssLinux", new Class<?>[] {Path.class}, Path.of("no-existe-xyz")), "archivo ausente");
        });
    }
}
