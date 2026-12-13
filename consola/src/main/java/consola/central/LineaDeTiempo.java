package consola.central;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Línea de tiempo de una corrida en CSV: {@code evento,timestamp_ms,nodo,detalle} (RFC 4180; {@code timestamp_ms}
 * son milisegundos de época del reloj de la consola, así que las diferencias entre filas son tiempos reales aunque
 * la consola y los nodos estén en PCs distintas).
 *
 * <p>Eventos que escribe la consola: {@code etapa_inicio}, {@code rol_iniciado}, {@code etapa_lista},
 * {@code etapa_fallo}, {@code nodos_activos}, {@code kill_enviado}, {@code kill_lider}, {@code lider_nuevo},
 * {@code primer_commit}, {@code recuperacion_lider_ms}, {@code recuperacion_commit_ms}, {@code nodo_relanzado},
 * {@code convergencia}, {@code detener_rol}, {@code detener_todo}, {@code timeout}.
 *
 * <p>Candado: {@code this} (synchronized) hace atómica cada fila y protege el archivo; abre en modo añadir, de modo
 * que varias invocaciones del CLI sobre la misma corrida acumulan filas. Cada fila se vacía a disco al escribirla.
 */
public final class LineaDeTiempo implements AutoCloseable {
    public static final String CABECERA = "evento,timestamp_ms,nodo,detalle";

    public record Fila(String evento, long ts, String nodo, String detalle) {}

    private final Path archivo;
    private final Writer out;
    private final List<Fila> filas = new ArrayList<>();
    private final List<Consumer<Fila>> oyentes = new ArrayList<>();

    public LineaDeTiempo(Path archivo) throws IOException {
        this.archivo = archivo;
        Files.createDirectories(archivo.toAbsolutePath().getParent());
        boolean nuevo = !Files.exists(archivo) || Files.size(archivo) == 0;
        this.out = Files.newBufferedWriter(archivo, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        if (nuevo) {
            out.write(CABECERA);
            out.write("\n");
            out.flush();
        }
    }

    public Path archivo() {
        return archivo;
    }

    public synchronized void alRegistrar(Consumer<Fila> oyente) {
        oyentes.add(oyente);
    }

    public Fila registrar(String evento, String nodo, String detalle) {
        return registrar(evento, System.currentTimeMillis(), nodo, detalle);
    }

    public synchronized Fila registrar(String evento, long ts, String nodo, String detalle) {
        Fila f = new Fila(evento, ts, nodo == null ? "" : nodo, detalle == null ? "" : detalle);
        try {
            out.write(formatear(f));
            out.write("\n");
            out.flush();
        } catch (IOException e) {
            System.err.println("no se pudo escribir la línea de tiempo: " + e.getMessage());
        }
        filas.add(f);
        for (Consumer<Fila> o : oyentes) o.accept(f);
        return f;
    }

    public synchronized List<Fila> filas() {
        return new ArrayList<>(filas);
    }

    @Override
    public synchronized void close() throws IOException {
        out.close();
    }

    /** Una fila como línea CSV (sin salto de línea final). */
    public static String formatear(Fila f) {
        return campo(f.evento()) + "," + f.ts() + "," + campo(f.nodo()) + "," + campo(f.detalle());
    }

    /** Escapa un campo: entre comillas si lleva coma, comilla o salto; los saltos se vuelven espacios. */
    static String campo(String s) {
        String t = s.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
        if (t.indexOf(',') >= 0 || t.indexOf('"') >= 0) return "\"" + t.replace("\"", "\"\"") + "\"";
        return t;
    }
}
