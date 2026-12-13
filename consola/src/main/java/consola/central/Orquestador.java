package consola.central;

import consola.protocolo.EstadoNodo;
import consola.protocolo.Mensaje;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Las operaciones de alto nivel de la consola sobre un {@link Despliegue}: arranque ordenado por etapas, estado de
 * los nodos, "matar líder" con medición de la recuperación, y detención total. Las usan el CLI y la GUI.
 *
 * <p>Hilos: cada operación corre en el hilo que la llama (el principal del CLI, o un hilo de operaciones de la GUI) y
 * se espera que no se lancen dos operaciones largas a la vez. {@code matarLider} crea un hilo demonio
 * {@code sonda} que propone una entrada tras el kill. No hay estado mutable compartido propio: el estado vive en los
 * agentes, en los nodos y en {@link LineaDeTiempo} (que tiene su propio candado).
 */
public final class Orquestador {
    public record FilaNodo(Despliegue.Nodo nodo, EstadoNodo estado) {}

    public record FilaProceso(String pc, String rol, long pid, long segundos, float cpu, long ramBytes, String estado) {}

    public record OpcionesMatar(boolean sonda, boolean relanzar, long timeoutMs) {
        public static OpcionesMatar porOmision() {
            return new OpcionesMatar(true, false, 60_000);
        }
    }

    /** Resultado de {@link #matarLider}; los tiempos son de la consola, en ms de época; 0 = no se observó. */
    public record Resultado(int lider, long tKill, int liderNuevo, long tLiderNuevo, long tPrimerCommit) {
        public long recuperacionLiderMs() {
            return tLiderNuevo == 0 ? -1 : tLiderNuevo - tKill;
        }

        public long recuperacionCommitMs() {
            return tPrimerCommit == 0 ? -1 : tPrimerCommit - tKill;
        }
    }

    private static final long PEDIDO_MS = 30_000;

    private final Consola consola;
    private final Despliegue d;
    private final LineaDeTiempo linea;
    private final Consumer<String> log;
    private final SondeoNodos sondeo = new SondeoNodos(400, 800);

    public Orquestador(Consola consola, Despliegue d, LineaDeTiempo linea, Consumer<String> log) {
        this.consola = consola;
        this.d = d;
        this.linea = linea;
        this.log = log;
    }

    public Despliegue despliegue() {
        return d;
    }

    private String idNodo(String rol) {
        for (Despliegue.Nodo n : d.nodos) if (n.rol().equals(rol)) return String.valueOf(n.id());
        return "";
    }

    // ------------------------------------------------------------------------------------------ arranque

    /** Arranque ordenado: etapa por etapa, esperando la condición de cada una antes de pasar a la siguiente. */
    public void arrancar(long esperaAgentesMs) throws IOException, InterruptedException {
        List<String> faltan = consola.esperarAgentes(d.pcs(), esperaAgentesMs);
        if (!faltan.isEmpty()) throw new IOException("faltan agentes conectados: " + faltan);
        // Se valida todo el despliegue antes de lanzar nada: ningún rol fuera de la lista blanca de su agente.
        for (Despliegue.Etapa e : d.etapas)
            for (Despliegue.Entrada en : e.roles()) {
                ConexionAgente ag = consola.agente(en.pc());
                if (ag == null) throw fallo(e, "el agente " + en.pc() + " no está conectado");
                if (!ag.roles.contains(en.rol()))
                    throw fallo(e, "el rol «" + en.rol() + "» no está en la lista blanca de " + en.pc());
            }
        linea.registrar("arranque", "", "despliegue=" + d.nombre + " algoritmo=" + d.algoritmo + " corrida=" + d.corrida);
        log.accept("arranque de «" + d.nombre + "» (algoritmo " + d.algoritmo + ", corrida " + d.corrida + ")");
        Set<String> iniciados = new HashSet<>();
        for (Despliegue.Etapa e : d.etapas) {
            long t0 = System.currentTimeMillis();
            linea.registrar("etapa_inicio", "", e.numero() + " " + e.nombre());
            List<CompletableFuture<Mensaje>> futuros = new ArrayList<>();
            for (Despliegue.Entrada en : e.roles()) {
                ConexionAgente ag = consola.agente(en.pc());
                if (ag == null) throw fallo(e, "el agente " + en.pc() + " no está conectado");
                if (!ag.roles.contains(en.rol()))
                    throw fallo(e, "el rol «" + en.rol() + "» no está en la lista blanca de " + en.pc());
                futuros.add(ag.pedir(id -> new Mensaje.Start(id, en.rol(), d.algoritmo, d.corrida, en.args())));
            }
            for (int i = 0; i < futuros.size(); i++) {
                Despliegue.Entrada en = e.roles().get(i);
                Mensaje r = esperar(futuros.get(i), PEDIDO_MS, en.pc());
                if (r instanceof Mensaje.Error er) throw fallo(e, en.pc() + ":" + en.rol() + ": " + er.mensaje());
                iniciados.add(en.rol());
                linea.registrar("rol_iniciado", idNodo(en.rol()), en.pc() + ":" + en.rol());
                log.accept("iniciado " + en.pc() + ":" + en.rol());
            }
            long limite = System.currentTimeMillis() + e.timeoutS() * 1000L;
            for (String cond : e.esperas()) {
                if (!esperarCondicion(cond, limite, iniciados))
                    throw fallo(e, "no se cumplió «" + cond + "» en " + e.timeoutS() + " s");
            }
            linea.registrar("etapa_lista", "", e.numero() + " " + e.nombre() + " ms=" + (System.currentTimeMillis() - t0));
            log.accept("etapa " + e.numero() + " «" + e.nombre() + "» lista");
        }
        log.accept("arranque completo");
    }

    private IOException fallo(Despliegue.Etapa e, String motivo) {
        linea.registrar("etapa_fallo", "", e.numero() + " " + e.nombre() + ": " + motivo);
        return new IOException("etapa " + e.numero() + " «" + e.nombre() + "»: " + motivo);
    }

    private static Mensaje esperar(CompletableFuture<Mensaje> f, long ms, String pc) throws IOException, InterruptedException {
        try {
            return f.get(ms, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("el agente " + pc + " no respondió en " + ms + " ms");
        } catch (ExecutionException e) {
            throw new IOException(e.getCause().getMessage());
        }
    }

    private boolean esperarCondicion(String cond, long limite, Set<String> iniciados) throws InterruptedException {
        if (cond.startsWith("pausa:")) {
            Thread.sleep((long) (Double.parseDouble(cond.substring(6)) * 1000));
            return true;
        }
        if (cond.startsWith("puerto:")) {
            String[] p = cond.substring(7).split(":");
            if (p.length != 2) return false;
            String host = d.hosts.getOrDefault(p[0], p[0]);
            int puerto = Integer.parseInt(p[1]);
            while (System.currentTimeMillis() < limite) {
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(host, puerto), 500);
                    return true;
                } catch (IOException e) {
                    Thread.sleep(200);
                }
            }
            return false;
        }
        // mainservers-activos: todos los nodos ya iniciados responden STATE_RESP con estado activo
        List<Despliegue.Nodo> esperados = new ArrayList<>();
        for (Despliegue.Nodo n : d.nodos) if (iniciados.contains(n.rol())) esperados.add(n);
        while (System.currentTimeMillis() < limite) {
            Map<Integer, EstadoNodo> m = sondeo.consultarTodos(esperados);
            boolean todos = !esperados.isEmpty();
            for (EstadoNodo e : m.values()) if (e == null || !e.activo()) todos = false;
            if (todos) {
                linea.registrar("nodos_activos", "", "n=" + esperados.size());
                return true;
            }
            Thread.sleep(200);
        }
        return false;
    }

    // ------------------------------------------------------------------------------------------ estado

    public List<FilaNodo> estado() {
        Map<Integer, EstadoNodo> m = sondeo.consultarTodos(d.nodos);
        List<FilaNodo> out = new ArrayList<>();
        for (Despliegue.Nodo n : d.nodos) out.add(new FilaNodo(n, m.get(n.id())));
        return out;
    }

    /** ¿Coinciden {@code hashHistorial} e índice confirmado en todos los nodos que responden (y hay al menos uno)? */
    public static boolean coinciden(List<FilaNodo> filas) {
        String hash = null;
        long commit = -1;
        for (FilaNodo f : filas) {
            if (f.estado() == null) continue;
            if (hash == null) {
                hash = f.estado().hashHex();
                commit = f.estado().indiceConfirmado();
            } else if (!hash.equals(f.estado().hashHex()) || commit != f.estado().indiceConfirmado()) {
                return false;
            }
        }
        return hash != null;
    }

    public static String formatearEstado(List<FilaNodo> filas) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "%-5s %-6s %-10s %-10s %-8s %-6s %-11s %-8s %s%n", "nodo", "pc", "estado", "rol",
                "época", "líder", "confirmado", "último", "hashHistorial"));
        int vivos = 0;
        List<EstadoNodo> es = new ArrayList<>();
        for (FilaNodo f : filas) {
            EstadoNodo e = f.estado();
            if (e == null) {
                b.append(String.format(Locale.ROOT, "%-5d %-6s %s%n", f.nodo().id(), f.nodo().pc(), "sin respuesta"));
                continue;
            }
            vivos++;
            es.add(e);
            String rol = e.rol() == 2 ? "LÍDER" : e.rol() == 1 ? "candidato" : "seguidor";
            b.append(String.format(Locale.ROOT, "%-5d %-6s %-10s %-10s %-8d %-6d %-11d %-8d %s%n", e.idNodo(), f.nodo().pc(),
                    e.activo() ? "activo" : "arrancando", rol, e.epoca(), e.idLider(), e.indiceConfirmado(),
                    e.ultimoIndice(), e.hashHex().length() > 16 ? e.hashHex().substring(0, 16) + "…" : e.hashHex()));
        }
        int lider = SelectorLider.elegir(es);
        b.append("líder: ").append(lider == 0 ? "ninguno visible" : "nodo " + lider).append(" | nodos que responden: ")
                .append(vivos).append('/').append(filas.size()).append(" | hash: ")
                .append(vivos == 0 ? "-" : coinciden(filas) ? "COINCIDEN" : "DIVERGEN").append('\n');
        return b.toString();
    }

    public List<FilaProceso> procesos() {
        List<FilaProceso> out = new ArrayList<>();
        for (ConexionAgente ag : consola.agentes()) {
            Set<String> vistos = new HashSet<>();
            try {
                Mensaje.StatusResp r = (Mensaje.StatusResp) ag.pedirYEsperar(Mensaje.Status::new, 5000);
                for (Mensaje.Proc p : r.procesos()) {
                    vistos.add(p.rol());
                    out.add(new FilaProceso(ag.idPc, p.rol(), p.pid(), p.segundos(), p.cpu(), p.ramBytes(),
                            p.corriendo() ? "en ejecución" : "detenido"));
                }
            } catch (IOException e) {
                out.add(new FilaProceso(ag.idPc, "?", 0, 0, 0, 0, "sin respuesta: " + e.getMessage()));
            }
            for (String rol : ag.roles) if (!vistos.contains(rol)) out.add(new FilaProceso(ag.idPc, rol, 0, 0, 0, 0, "sin iniciar"));
        }
        return out;
    }

    public static String formatearProcesos(List<FilaProceso> filas) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "%-6s %-18s %-8s %-9s %-7s %-9s %s%n", "pc", "rol", "pid", "activo(s)", "cpu%",
                "ram(MiB)", "estado"));
        for (FilaProceso f : filas)
            b.append(String.format(Locale.ROOT, "%-6s %-18s %-8s %-9s %-7.1f %-9.1f %s%n", f.pc(), f.rol(),
                    f.pid() == 0 ? "-" : String.valueOf(f.pid()), f.pid() == 0 ? "-" : String.valueOf(f.segundos()), f.cpu(),
                    f.ramBytes() / 1048576.0, f.estado()));
        return b.toString();
    }

    // ------------------------------------------------------------------------------------------ matar líder

    /** Mata al líder y mide la recuperación: líder nuevo visible y primera confirmación después de la caída. */
    public Resultado matarLider(OpcionesMatar o) throws IOException, InterruptedException {
        Map<Integer, EstadoNodo> antes = sondeo.consultarTodos(d.nodos);
        List<EstadoNodo> vivosAntes = new ArrayList<>();
        for (EstadoNodo e : antes.values()) if (e != null) vivosAntes.add(e);
        int lider = SelectorLider.elegir(vivosAntes);
        if (lider == 0) throw new IOException("no hay un líder identificable (¿están activos los nodos?)");
        Despliegue.Nodo nl = d.nodo(lider);
        if (nl == null) throw new IOException("el líder " + lider + " no está en el despliegue");
        ConexionAgente ag = consola.agente(nl.pc());
        if (ag == null) throw new IOException("el agente " + nl.pc() + " (del líder " + lider + ") no está conectado");
        long baseCommit = 0;
        for (EstadoNodo e : vivosAntes) baseCommit = Math.max(baseCommit, e.indiceConfirmado());
        EstadoNodo eLider = antes.get(lider);
        String ctx = "pc=" + nl.pc() + " rol=" + nl.rol() + " algoritmo=" + d.algoritmo + " epoca="
                + (eLider == null ? "?" : eLider.epoca()) + " confirmado=" + baseCommit;
        linea.registrar("kill_enviado", String.valueOf(lider), ctx);
        ag.pedirYEsperar(id -> new Mensaje.Kill(id, nl.rol()), PEDIDO_MS);
        long tKill = linea.registrar("kill_lider", String.valueOf(lider), ctx).ts();
        log.accept("matado el líder: nodo " + lider + " en " + nl.pc());

        List<Despliegue.Nodo> sobrevivientes = new ArrayList<>(d.nodos);
        sobrevivientes.removeIf(n -> n.id() == lider);
        AtomicLong tCommit = new AtomicLong(0);
        Thread sonda = null;
        if (o.sonda() && !sobrevivientes.isEmpty()) {
            sonda = new Thread(() -> {
                try (Proponente p = new Proponente(sobrevivientes, "sonda")) {
                    long idx = p.proponer("sonda de recuperacion", o.timeoutMs());
                    long t = System.currentTimeMillis();
                    if (tCommit.compareAndSet(0, t))
                        linea.registrar("primer_commit", t, "", "indice=" + idx + " via=sonda");
                } catch (IOException e) {
                    log.accept("la sonda no logró confirmar: " + e.getMessage());
                }
            }, "sonda");
            sonda.setDaemon(true);
            sonda.start();
        }

        long fin = tKill + o.timeoutMs();
        long tLider = 0;
        int liderNuevo = 0;
        while (System.currentTimeMillis() < fin && (tLider == 0 || tCommit.get() == 0)) {
            List<Despliegue.Nodo> vivosNodos = sobrevivientes;
            Map<Integer, EstadoNodo> m = sondeo.consultarTodos(vivosNodos);
            List<EstadoNodo> vivos = new ArrayList<>();
            for (EstadoNodo e : m.values()) if (e != null) vivos.add(e);
            if (tLider == 0) {
                int nuevo = SelectorLider.liderNuevo(vivos, lider);
                if (nuevo != 0) {
                    tLider = System.currentTimeMillis();
                    liderNuevo = nuevo;
                    EstadoNodo en = m.get(nuevo);
                    linea.registrar("lider_nuevo", tLider, String.valueOf(nuevo), "epoca=" + en.epoca() + " ronda=" + en.ronda()
                            + " confirmado=" + en.indiceConfirmado());
                    log.accept("líder nuevo: nodo " + nuevo + " (" + (tLider - tKill) + " ms tras el kill)");
                }
            }
            if (!o.sonda() && tCommit.get() == 0) {
                long max = 0;
                for (EstadoNodo e : vivos) max = Math.max(max, e.indiceConfirmado());
                if (max > baseCommit) {
                    long t = System.currentTimeMillis();
                    if (tCommit.compareAndSet(0, t))
                        linea.registrar("primer_commit", t, "", "indice=" + max + " via=estado");
                }
            }
            Thread.sleep(25);
        }
        if (sonda != null) sonda.join(1000);
        if (tLider == 0) linea.registrar("timeout", "", "no se observó un líder nuevo en " + o.timeoutMs() + " ms");
        if (tCommit.get() == 0) linea.registrar("timeout", "", "no se observó un commit en " + o.timeoutMs()
                + " ms" + (o.sonda() ? "" : " (sin sonda: hace falta carga externa)"));
        Resultado r = new Resultado(lider, tKill, liderNuevo, tLider, tCommit.get());
        long ahora = System.currentTimeMillis();
        if (tLider != 0) linea.registrar("recuperacion_lider_ms", ahora, String.valueOf(liderNuevo), "ms=" + r.recuperacionLiderMs());
        if (tCommit.get() != 0) linea.registrar("recuperacion_commit_ms", ahora, "", "ms=" + r.recuperacionCommitMs());

        if (o.relanzar()) relanzar(nl, o.timeoutMs());
        return r;
    }

    private void relanzar(Despliegue.Nodo nl, long timeoutMs) throws IOException, InterruptedException {
        ConexionAgente ag = consola.agente(nl.pc());
        if (ag == null) throw new IOException("el agente " + nl.pc() + " no está conectado para relanzar");
        ag.pedirYEsperar(id -> new Mensaje.Restart(id, nl.rol()), PEDIDO_MS);
        linea.registrar("nodo_relanzado", String.valueOf(nl.id()), "pc=" + nl.pc() + " rol=" + nl.rol());
        long fin = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < fin) {
            List<FilaNodo> filas = estado();
            boolean todos = true;
            for (FilaNodo f : filas) if (f.estado() == null || !f.estado().activo()) todos = false;
            if (todos && coinciden(filas)) {
                linea.registrar("convergencia", "", "confirmado=" + filas.get(0).estado().indiceConfirmado() + " hash="
                        + filas.get(0).estado().hashHex().substring(0, 16));
                return;
            }
            Thread.sleep(200);
        }
        linea.registrar("timeout", String.valueOf(nl.id()), "sin convergencia tras relanzar en " + timeoutMs + " ms");
    }

    // ------------------------------------------------------------------------------------------ detener

    /** Detiene con gracia todos los roles del despliegue, en orden inverso al de arranque. */
    public void detenerTodo() throws InterruptedException {
        List<Despliegue.Etapa> inversa = new ArrayList<>(d.etapas);
        Collections.reverse(inversa);
        for (Despliegue.Etapa e : inversa) {
            Map<Despliegue.Entrada, CompletableFuture<Mensaje>> fs = new java.util.LinkedHashMap<>();
            for (Despliegue.Entrada en : e.roles()) {
                ConexionAgente ag = consola.agente(en.pc());
                if (ag == null) {
                    log.accept("agente " + en.pc() + " no conectado: no se detiene " + en.rol());
                    continue;
                }
                fs.put(en, ag.pedir(id -> new Mensaje.Stop(id, en.rol())));
            }
            for (Map.Entry<Despliegue.Entrada, CompletableFuture<Mensaje>> x : fs.entrySet()) {
                Despliegue.Entrada en = x.getKey();
                try {
                    Mensaje r = x.getValue().get(PEDIDO_MS, TimeUnit.MILLISECONDS);
                    if (r instanceof Mensaje.Error er && er.codigo() != Mensaje.Error.NO_EN_EJECUCION)
                        log.accept("no se pudo detener " + en.rol() + ": " + er.mensaje());
                    else {
                        linea.registrar("detener_rol", idNodo(en.rol()), en.pc() + ":" + en.rol()
                                + (r instanceof Mensaje.Error ? " (ya detenido)" : ""));
                        log.accept("detenido " + en.pc() + ":" + en.rol());
                    }
                } catch (ExecutionException | TimeoutException ex) {
                    log.accept("sin respuesta al detener " + en.rol() + ": " + ex.getMessage());
                }
            }
        }
        linea.registrar("detener_todo", "", "despliegue=" + d.nombre);
    }

    // ------------------------------------------------------------------------------------------ carga

    /** Propone {@code n} entradas {@code MANUAL_ENTRY}; devuelve el índice de la última. Genera commits para las pruebas. */
    public long proponer(int n, long plazoPorEntradaMs) throws IOException {
        long ultimo = 0;
        try (Proponente p = new Proponente(d.nodos, "cli")) {
            for (int i = 0; i < n; i++) ultimo = p.proponer("entrada de prueba " + i, plazoPorEntradaMs);
        }
        return ultimo;
    }
}
