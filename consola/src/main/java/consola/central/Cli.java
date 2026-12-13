package consola.central;

import consola.protocolo.Mensaje;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Modo línea de comandos (sin GUI), para benchmarks desatendidos:
 * <pre>
 * consola cli [opciones] arrancar [despliegue] [--algoritmo vr|...] [--corrida nombre]
 * consola cli [opciones] estado [--verificar]
 * consola cli [opciones] matar-lider [--sin-sonda] [--relanzar] [--timeout s]
 * consola cli [opciones] detener-todo
 * consola cli [opciones] proponer &lt;n&gt;
 * consola cli [opciones] procesos | agentes | logs &lt;pc&gt; &lt;rol&gt; [n] | iniciar|detener|matar &lt;pc&gt; &lt;rol&gt;
 * consola cli [opciones]            (sin comando: lee comandos de la entrada estándar, uno por línea, hasta "salir")
 * opciones: --despliegue f  --datos dir  --puerto n  --espera-agentes s  --csv archivo
 * </pre>
 * Cada invocación abre la consola, espera a que reconecten los agentes (los procesos de los agentes siguen vivos
 * entre invocaciones), hace lo pedido y termina. Código de salida: 0 bien, 1 error, 2 uso, 3 {@code estado --verificar}
 * con nodos caídos o que divergen.
 *
 * <p>Hilo: todo corre en el hilo principal; los demás son los de {@link Consola} y {@link SondeoNodos}.
 */
public final class Cli {
    private final PrintStream out;
    private final PrintStream err;

    public Cli(PrintStream out, PrintStream err) {
        this.out = out;
        this.err = err;
    }

    private String despliegueArg, datosArg = "data/consola", csvArg;
    private int puertoArg = -1;
    private long esperaAgentesS = 30;
    private Sesion sesion;

    /** @return código de salida */
    public int ejecutar(List<String> args) throws Exception {
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            switch (a) {
                case "--despliegue" -> despliegueArg = valor(args, ++i, a);
                case "--datos" -> datosArg = valor(args, ++i, a);
                case "--puerto" -> puertoArg = Integer.parseInt(valor(args, ++i, a));
                case "--espera-agentes" -> esperaAgentesS = Long.parseLong(valor(args, ++i, a));
                case "--csv" -> csvArg = valor(args, ++i, a);
                default -> rest.add(a);
            }
        }
        try {
            if (rest.isEmpty()) return repl();
            return comando(rest);
        } finally {
            if (sesion != null) sesion.close();
        }
    }

    private static String valor(List<String> a, int i, String opcion) {
        if (i >= a.size()) throw new IllegalArgumentException("falta el valor de " + opcion);
        return a.get(i);
    }

    private int repl() throws Exception {
        err.println("consola lista; comandos: arrancar, estado, matar-lider, detener-todo, proponer, procesos, agentes, logs, salir");
        BufferedReader r = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String linea;
        int ultimo = 0;
        while ((linea = r.readLine()) != null) {
            linea = linea.trim();
            if (linea.isEmpty() || linea.startsWith("#")) continue;
            if (linea.equals("salir") || linea.equals("exit")) break;
            try {
                ultimo = comando(Despliegue.tokens(linea));
            } catch (IOException | IllegalArgumentException e) {
                err.println("error: " + e.getMessage());
                ultimo = 1;
            }
        }
        return ultimo;
    }

    private Path datos() {
        return Path.of(datosArg);
    }

    /** Abre la sesión la primera vez; {@code arrancar} puede traer su propio archivo y reemplaza el vigente. */
    private Sesion sesion(String archivo, String algoritmo, String corrida, boolean guardar) throws IOException {
        if (sesion != null) return sesion;
        Path f = archivo != null ? Path.of(archivo) : despliegueArg != null ? Path.of(despliegueArg) : datos().resolve(Sesion.ACTUAL);
        if (!Files.exists(f)) throw new IOException("no hay despliegue: " + f + " (use arrancar <despliegue> o --despliegue)");
        Despliegue d = Despliegue.cargar(f);
        if (algoritmo != null || corrida != null) d = d.con(algoritmo, corrida);
        sesion = Sesion.abrir(d, datos(), puertoArg, csvArg == null ? null : Path.of(csvArg), guardar, m -> err.println("  " + m));
        return sesion;
    }

    private int comando(List<String> p) throws Exception {
        String cmd = p.get(0);
        List<String> a = p.subList(1, p.size());
        switch (cmd) {
            case "arrancar": {
                String archivo = null, alg = null, corrida = null;
                for (int i = 0; i < a.size(); i++) {
                    switch (a.get(i)) {
                        case "--algoritmo" -> alg = valor(a, ++i, "--algoritmo");
                        case "--corrida" -> corrida = valor(a, ++i, "--corrida");
                        default -> archivo = a.get(i);
                    }
                }
                if (sesion != null && (archivo != null || alg != null || corrida != null)) {
                    sesion.close(); // otro despliegue o corrida: se reabre con el nuevo
                    sesion = null;
                }
                Sesion s = sesion(archivo, alg, corrida, true);
                s.orquestador.arrancar(esperaAgentesS * 1000);
                out.println("arranque completo; corrida " + s.despliegue.corrida + "; línea de tiempo: " + s.linea.archivo());
                return 0;
            }
            case "estado": {
                Sesion s = sesionConAgentes();
                boolean verificar = a.contains("--verificar");
                // --verificar reintenta hasta que todos estén activos y coincidan (los seguidores se enteran del índice
                // confirmado con un latido de retraso); --esperar <s> cambia el plazo (10 s por omisión)
                int ie = a.indexOf("--esperar");
                long plazo = verificar ? (ie >= 0 ? Long.parseLong(valor(a, ie + 1, "--esperar")) : 10) * 1000 : 0;
                long fin = System.currentTimeMillis() + plazo;
                List<Orquestador.FilaNodo> filas;
                boolean bien;
                while (true) {
                    filas = s.orquestador.estado();
                    boolean todos = true;
                    for (Orquestador.FilaNodo f : filas) if (f.estado() == null || !f.estado().activo()) todos = false;
                    bien = todos && Orquestador.coinciden(filas);
                    if (!verificar || bien || System.currentTimeMillis() >= fin) break;
                    Thread.sleep(200);
                }
                out.print(Orquestador.formatearEstado(filas));
                return verificar && !bien ? 3 : 0;
            }
            case "matar-lider": {
                Sesion s = sesionConAgentes();
                boolean sonda = !a.contains("--sin-sonda"), relanzar = a.contains("--relanzar");
                long timeout = 60_000;
                int i = a.indexOf("--timeout");
                if (i >= 0) timeout = Long.parseLong(valor(a, i + 1, "--timeout")) * 1000;
                Orquestador.Resultado r = s.orquestador.matarLider(new Orquestador.OpcionesMatar(sonda, relanzar, timeout));
                out.println("líder muerto: nodo " + r.lider() + "; líder nuevo: "
                        + (r.liderNuevo() == 0 ? "no observado" : "nodo " + r.liderNuevo() + " a " + r.recuperacionLiderMs() + " ms")
                        + "; primer commit: " + (r.recuperacionCommitMs() < 0 ? "no observado" : r.recuperacionCommitMs() + " ms")
                        + "; línea de tiempo: " + s.linea.archivo());
                return r.liderNuevo() != 0 && r.recuperacionCommitMs() >= 0 ? 0 : 1;
            }
            case "detener-todo": {
                Sesion s = sesionConAgentes();
                s.orquestador.detenerTodo();
                out.println("detenido");
                return 0;
            }
            case "proponer": {
                Sesion s = sesionConAgentes();
                int n = a.isEmpty() ? 1 : Integer.parseInt(a.get(0));
                long t0 = System.nanoTime();
                long ultimo = s.orquestador.proponer(n, 15_000);
                out.println(n + " entradas confirmadas; último índice " + ultimo + "; " + (System.nanoTime() - t0) / 1_000_000 + " ms");
                return 0;
            }
            case "procesos": {
                Sesion s = sesionConAgentes();
                out.print(Orquestador.formatearProcesos(s.orquestador.procesos()));
                return 0;
            }
            case "agentes": {
                Sesion s = sesionConAgentes();
                for (ConexionAgente c : s.consola.agentes()) out.println(c.idPc + " " + c.so + " roles " + c.roles);
                return 0;
            }
            case "logs": {
                Sesion s = sesionConAgentes();
                if (a.size() < 2) throw new IllegalArgumentException("uso: logs <pc> <rol> [n]");
                ConexionAgente c = agente(s, a.get(0));
                long n = a.size() > 2 ? Long.parseLong(a.get(2)) : 50;
                Mensaje.LogsResp r = (Mensaje.LogsResp) c.pedirYEsperar(id -> new Mensaje.Logs(id, a.get(1), n), 10_000);
                for (String l : r.lineas()) out.println(l);
                return 0;
            }
            case "iniciar":
            case "detener":
            case "matar": {
                Sesion s = sesionConAgentes();
                if (a.size() < 2) throw new IllegalArgumentException("uso: " + cmd + " <pc> <rol>");
                ConexionAgente c = agente(s, a.get(0));
                String rol = a.get(1);
                Despliegue.Entrada en = s.despliegue.entradaDe(rol);
                if (cmd.equals("iniciar"))
                    c.pedirYEsperar(id -> new Mensaje.Start(id, rol, s.despliegue.algoritmo, s.despliegue.corrida,
                            en == null ? List.of() : en.args()), 30_000);
                else if (cmd.equals("detener")) c.pedirYEsperar(id -> new Mensaje.Stop(id, rol), 30_000);
                else c.pedirYEsperar(id -> new Mensaje.Kill(id, rol), 30_000);
                out.println("ok");
                return 0;
            }
            default:
                err.println("comando desconocido: " + cmd);
                return 2;
        }
    }

    private Sesion sesionConAgentes() throws IOException, InterruptedException {
        boolean nueva = sesion == null;
        Sesion s = sesion(null, null, null, false);
        if (nueva) {
            List<String> faltan = s.consola.esperarAgentes(s.despliegue.pcs(), esperaAgentesS * 1000);
            if (!faltan.isEmpty()) throw new IOException("faltan agentes conectados: " + faltan);
        }
        return s;
    }

    private static ConexionAgente agente(Sesion s, String pc) throws IOException {
        ConexionAgente c = s.consola.agente(pc);
        if (c == null) throw new IOException("el agente " + pc + " no está conectado");
        return c;
    }
}
