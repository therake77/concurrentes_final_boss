package mainserver.node;

import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import mainserver.camaras.EstadoCamara;
import mainserver.consensus.EngineState;
import mainserver.monitor.Fuente;
import mainserver.monitor.MonitorConsola;
import mainserver.monitor.MonitorVentana;
import mainserver.reconocimiento.VistaCamaras;

/**
 * Lo que muestran los monitores de esta instancia (D-36), leído del nodo. Arranca la ventana Swing, o la consola con
 * {@code --sin-ventana} o en una PC sin entorno gráfico. Sin hilos ni candados propios: lee con los métodos
 * {@code synchronized} de la máquina de estados y las copias del pipeline.
 */
final class MonitorNodo implements Fuente {
    private final Node node;

    MonitorNodo(Node node) {
        this.node = node;
    }

    static void iniciar(Node node, boolean sinVentana) {
        MonitorNodo f = new MonitorNodo(node);
        if (sinVentana || GraphicsEnvironment.isHeadless()) {
            if (!sinVentana) Node.log("monitor: sin entorno gráfico; el log se muestra en la consola");
            new MonitorConsola(f, System.out).iniciar();
        } else {
            new MonitorVentana(f).iniciar();
        }
    }

    @Override
    public int idInstancia() {
        return node.self;
    }

    @Override
    public String estadoNodo() {
        EngineState st = node.engine().state();
        Object[] p = node.sm.progress();
        String hash = Hex.of((byte[]) p[1]).substring(0, 16);
        StringBuilder b = new StringBuilder();
        b.append("nodo ").append(node.self).append(" ").append(node.algorithmName).append(" ").append(st.role)
                .append(", líder ").append(st.leaderId).append(", época ").append(st.term)
                .append(", confirmado ").append(p[0]).append(", hashHistorial ").append(hash).append("…");
        b.append(node.active() ? "" : " (no activo)");
        if (node.ia() != null) b.append(" | IA: ").append(node.ia().conectados());
        StringBuilder vivas = new StringBuilder();
        for (int id : node.ids) if (node.sm.viva(id)) vivas.append(vivas.length() == 0 ? "" : ",").append(id);
        b.append(" | vivas: ").append(vivas);
        if (node.camaras() != null) {
            b.append(" | cámaras: ").append(node.camaras().estados().size());
            if (!node.camaras().sano()) b.append(" (módulo caído: ").append(node.camaras().motivoFalla()).append(')');
        }
        return b.toString();
    }

    @Override
    public void alAplicar(Consumer<Entrada> oyente) {
        node.applier.alAplicar(a -> oyente.accept(new Entrada(a.indice(), a.entrada(), a.resultado())));
    }

    @Override
    public List<Entrada> recientes(int n) {
        List<Entrada> l = new ArrayList<>();
        synchronized (node.sm) {
            long ultimo = node.sm.lastIndex();
            for (long i = Math.max(1, ultimo - n + 1); i <= ultimo; i++) {
                byte[] o = node.sm.originalEntry(i);
                int r = o.length == 0 ? StateMachine.INTERNAL
                        : Arrays.equals(node.sm.clientView(i), MaquinaEstados.LAPIDA) ? -1 : StateMachine.OK;
                l.add(new Entrada(i, o, r));
            }
        }
        return l;
    }

    @Override
    public String nombre(int personaId) {
        for (MaquinaEstados.Persona p : node.sm.personas()) if (p.id() == personaId) return p.nombre();
        return null;
    }

    @Override
    public String nombreCamara(int camara) {
        for (MaquinaEstados.Camara c : node.sm.camaras()) if (c.id() == camara) return c.nombre();
        return null;
    }

    @Override
    public List<VistaCamaras.Fotograma> fotogramas() {
        return node.camaras() == null ? List.of() : node.camaras().vista().fotogramas();
    }

    @Override
    public List<EstadoCamara> camaras() {
        return node.camaras() == null ? List.of() : node.camaras().estados();
    }
}
