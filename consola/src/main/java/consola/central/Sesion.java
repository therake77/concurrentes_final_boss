package consola.central;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Lo que comparten el CLI y la GUI: la consola escuchando, el despliegue vigente, su línea de tiempo y el
 * orquestador. Se crea con el despliegue ya resuelto (corrida incluida).
 */
public final class Sesion implements AutoCloseable {
    public static final String ACTUAL = "despliegue-actual.properties";

    public final Consola consola;
    public final Despliegue despliegue;
    public final LineaDeTiempo linea;
    public final Orquestador orquestador;
    public final Path datos;

    private Sesion(Consola c, Despliegue d, LineaDeTiempo l, Orquestador o, Path datos) {
        this.consola = c;
        this.despliegue = d;
        this.linea = l;
        this.orquestador = o;
        this.datos = datos;
    }

    /**
     * @param puerto  puerto de escucha; negativo = el del despliegue
     * @param csv     archivo de la línea de tiempo; {@code null} = {@code <datos>/<corrida>/linea-de-tiempo.csv}
     * @param guardar guardar el despliegue como el vigente para los comandos siguientes
     */
    public static Sesion abrir(Despliegue d, Path datos, int puerto, Path csv, boolean guardar, Consumer<String> log)
            throws IOException {
        if (guardar) d.guardar(datos.resolve(ACTUAL));
        Consola c = new Consola(puerto >= 0 ? puerto : d.puerto, d.token, log);
        c.iniciar();
        Path archivo = csv != null ? csv : datos.resolve(d.corrida).resolve("linea-de-tiempo.csv");
        LineaDeTiempo l = new LineaDeTiempo(archivo);
        return new Sesion(c, d, l, new Orquestador(c, d, l, log), datos);
    }

    @Override
    public void close() {
        consola.close();
        try {
            linea.close();
        } catch (IOException ignorado) {
            // cerrando
        }
    }
}
