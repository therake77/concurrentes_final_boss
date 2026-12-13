package consola.central;

import consola.protocolo.EstadoNodo;
import consola.protocolo.Mensaje;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.DefaultTableModel;

/**
 * GUI Swing de la consola (como el monitor de D-36, solo JDK): tabla de procesos de todos los agentes, tabla de
 * nodos con rol, época, líder, índice confirmado y hash, y los botones "Arrancar", "Matar líder" y "Detener todo".
 *
 * <p>Hilos: el de despachos de eventos (EDT) toca solo los componentes; las operaciones (arrancar, matar líder...)
 * corren en {@code operaciones} (un hilo, una a la vez, para no mezclar un arranque con un kill); el refresco
 * periódico corre en {@code refresco} (un hilo) y entrega los datos al EDT con {@code invokeLater}. Un
 * {@code AtomicBoolean} evita que se acumulen refrescos si un nodo tarda en contestar.
 */
public final class VentanaConsola {
    private final JFrame ventana = new JFrame("Consola de despliegue — CC4P1");
    private final DefaultTableModel modeloProcesos = modelo("pc", "rol", "pid", "activo (s)", "cpu %", "ram (MiB)", "estado");
    private final DefaultTableModel modeloNodos = modelo("nodo", "pc", "estado", "rol", "época", "líder", "confirmado",
            "último", "hashHistorial");
    private final JTable tablaProcesos = new JTable(modeloProcesos);
    private final JTextArea registro = new JTextArea(10, 100);
    private final JLabel estado = new JLabel("sin despliegue");
    private final JComboBox<String> algoritmo = new JComboBox<>(new String[] {"(del archivo)", "vr", "tendermint", "narwhal", "hotstuff"});
    private final ExecutorService operaciones = Executors.newSingleThreadExecutor(r -> demonio(r, "gui-operaciones"));
    private final ExecutorService refresco = Executors.newSingleThreadExecutor(r -> demonio(r, "gui-refresco"));
    private final AtomicBoolean refrescando = new AtomicBoolean();
    private final String datos;
    private final int puerto;
    private final DateTimeFormatter hora = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private volatile Sesion sesion;
    private final JButton[] botones;

    private static Thread demonio(Runnable r, String n) {
        Thread t = new Thread(r, n);
        t.setDaemon(true);
        return t;
    }

    private static DefaultTableModel modelo(String... cols) {
        return new DefaultTableModel(cols, 0) {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
    }

    public VentanaConsola(String datos, int puerto) {
        this.datos = datos;
        this.puerto = puerto;
        JButton cargar = new JButton("Cargar despliegue…");
        JButton arrancar = new JButton("Arrancar");
        JButton matarLider = new JButton("Matar líder");
        JButton detener = new JButton("Detener todo");
        JButton iniciar = new JButton("Iniciar rol");
        JButton parar = new JButton("Detener rol");
        JButton matar = new JButton("Matar rol");
        JButton logs = new JButton("Ver logs");
        matarLider.setName("matarLider");
        arrancar.setName("arrancar");
        detener.setName("detener");
        botones = new JButton[] {arrancar, matarLider, detener, iniciar, parar, matar, logs};
        cargar.addActionListener(e -> cargarDespliegue());
        arrancar.addActionListener(e -> operacion("arrancar", s -> s.orquestador.arrancar(30_000)));
        matarLider.addActionListener(e -> operacion("matar líder", s -> {
            Orquestador.Resultado r = s.orquestador.matarLider(Orquestador.OpcionesMatar.porOmision());
            mensaje("líder " + r.lider() + " muerto; recuperación: líder nuevo " + r.recuperacionLiderMs() + " ms, primer commit "
                    + r.recuperacionCommitMs() + " ms");
        }));
        detener.addActionListener(e -> operacion("detener todo", s -> s.orquestador.detenerTodo()));
        iniciar.addActionListener(e -> sobreRol("iniciar"));
        parar.addActionListener(e -> sobreRol("detener"));
        matar.addActionListener(e -> sobreRol("matar"));
        logs.addActionListener(e -> sobreRol("logs"));
        for (JButton b : botones) b.setEnabled(false);

        JPanel barra = new JPanel(new FlowLayout(FlowLayout.LEFT));
        barra.add(cargar);
        barra.add(new JLabel("algoritmo:"));
        barra.add(algoritmo);
        barra.add(arrancar);
        barra.add(matarLider);
        barra.add(detener);
        barra.add(new JLabel("   |   proceso seleccionado:"));
        for (int i = 3; i < botones.length; i++) barra.add(botones[i]);

        JTable tablaNodos = new JTable(modeloNodos);
        registro.setEditable(false);
        registro.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JSplitPane tablas = new JSplitPane(JSplitPane.VERTICAL_SPLIT, titulada(tablaProcesos), titulada(tablaNodos));
        tablas.setResizeWeight(0.5);
        JSplitPane todo = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tablas, new JScrollPane(registro));
        todo.setResizeWeight(0.7);
        ventana.setLayout(new BorderLayout());
        ventana.add(barra, BorderLayout.NORTH);
        ventana.add(todo, BorderLayout.CENTER);
        ventana.add(estado, BorderLayout.SOUTH);
        ventana.setPreferredSize(new Dimension(1100, 720));
        ventana.pack();
        ventana.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        new Timer(1000, e -> refrescar()).start();
    }

    private static JScrollPane titulada(JTable t) {
        return new JScrollPane(t);
    }

    public void mostrar() {
        ventana.setVisible(true);
    }

    public JFrame ventana() {
        return ventana;
    }

    /** Abre la sesión con un despliegue ya cargado. */
    public void usar(Despliegue d, boolean guardar) throws IOException {
        Sesion vieja = sesion;
        if (vieja != null) vieja.close();
        String alg = (String) algoritmo.getSelectedItem();
        Despliegue efectivo = alg == null || alg.startsWith("(") ? d : d.con(alg, null);
        Sesion s = Sesion.abrir(efectivo, Path.of(datos), puerto, null, guardar, this::mensaje);
        s.linea.alRegistrar(f -> mensaje("[tiempo] " + LineaDeTiempo.formatear(f)));
        s.consola.alCambiarAgentes(this::refrescarYa);
        sesion = s;
        SwingUtilities.invokeLater(() -> {
            for (JButton b : botones) b.setEnabled(true);
            estado.setText("despliegue «" + efectivo.nombre + "», algoritmo " + efectivo.algoritmo + ", corrida " + efectivo.corrida
                    + ", escuchando agentes en el puerto " + s.consola.puerto() + ", CSV: " + s.linea.archivo());
        });
    }

    private void cargarDespliegue() {
        JFileChooser fc = new JFileChooser(new File("config"));
        if (fc.showOpenDialog(ventana) != JFileChooser.APPROVE_OPTION) return;
        try {
            usar(Despliegue.cargar(fc.getSelectedFile().toPath()), true);
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(ventana, ex.getMessage(), "Despliegue inválido", JOptionPane.ERROR_MESSAGE);
        }
    }

    interface Op {
        void correr(Sesion s) throws Exception;
    }

    private void operacion(String nombre, Op op) {
        Sesion s = sesion;
        if (s == null) return;
        operaciones.execute(() -> {
            mensaje("» " + nombre);
            try {
                op.correr(s);
                mensaje("» " + nombre + ": terminado");
            } catch (Exception e) {
                mensaje("» " + nombre + ": ERROR " + e.getMessage());
            }
            refrescarYa();
        });
    }

    private void sobreRol(String accion) {
        int fila = tablaProcesos.getSelectedRow();
        if (fila < 0) {
            mensaje("seleccione un proceso en la tabla");
            return;
        }
        String pc = (String) modeloProcesos.getValueAt(fila, 0), rol = (String) modeloProcesos.getValueAt(fila, 1);
        operacion(accion + " " + pc + ":" + rol, s -> {
            ConexionAgente c = s.consola.agente(pc);
            if (c == null) throw new IOException("agente " + pc + " no conectado");
            Despliegue.Entrada en = s.despliegue.entradaDe(rol);
            switch (accion) {
                case "iniciar" -> c.pedirYEsperar(id -> new Mensaje.Start(id, rol, s.despliegue.algoritmo, s.despliegue.corrida,
                        en == null ? List.of() : en.args()), 30_000);
                case "detener" -> c.pedirYEsperar(id -> new Mensaje.Stop(id, rol), 30_000);
                case "matar" -> c.pedirYEsperar(id -> new Mensaje.Kill(id, rol), 30_000);
                default -> {
                    Mensaje.LogsResp r = (Mensaje.LogsResp) c.pedirYEsperar(id -> new Mensaje.Logs(id, rol, 40), 10_000);
                    mensaje("--- últimas líneas de " + pc + ":" + rol + " ---\n" + String.join("\n", r.lineas()));
                }
            }
        });
    }

    void mensaje(String m) {
        String linea = LocalTime.now().format(hora) + " " + m + "\n";
        SwingUtilities.invokeLater(() -> {
            registro.append(linea);
            registro.setCaretPosition(registro.getDocument().getLength());
        });
    }

    private void refrescarYa() {
        refrescar();
    }

    /** Pide los datos en el hilo de refresco y los pone en las tablas desde el EDT. */
    private void refrescar() {
        Sesion s = sesion;
        if (s == null || !refrescando.compareAndSet(false, true)) return;
        refresco.execute(() -> {
            try {
                List<Orquestador.FilaProceso> ps = s.orquestador.procesos();
                List<Orquestador.FilaNodo> ns = s.orquestador.estado();
                SwingUtilities.invokeLater(() -> pintar(ps, ns));
            } finally {
                refrescando.set(false);
            }
        });
    }

    /** Para la prueba de humo: refresca de forma síncrona y devuelve "filasProcesos/filasNodos". */
    public String refrescarSincrono() throws Exception {
        Sesion s = sesion;
        List<Orquestador.FilaProceso> ps = s.orquestador.procesos();
        List<Orquestador.FilaNodo> ns = s.orquestador.estado();
        SwingUtilities.invokeAndWait(() -> pintar(ps, ns));
        return modeloProcesos.getRowCount() + "/" + modeloNodos.getRowCount();
    }

    /** Pulsa un botón por su nombre (prueba de humo). */
    public void pulsar(String nombre) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            for (JButton b : botones) if (nombre.equals(b.getName())) b.doClick();
        });
    }

    /**
     * Prueba de humo completa sin ratón: pulsa "Arrancar", "Matar líder" y "Detener todo" con {@code doClick} y espera
     * en la línea de tiempo los eventos que cada uno debe dejar. Devuelve un resumen o lanza si algo no ocurre.
     */
    public String humoCompleto() throws Exception {
        Sesion s = sesion;
        pulsar("arrancar");
        esperarEvento(s, "etapa_lista", 90_000);
        pulsar("matarLider");
        esperarEvento(s, "recuperacion_commit_ms", 90_000);
        pulsar("detener");
        esperarEvento(s, "detener_todo", 60_000);
        Thread.sleep(1500);
        StringBuilder b = new StringBuilder();
        for (LineaDeTiempo.Fila f : s.linea.filas()) b.append(LineaDeTiempo.formatear(f)).append('\n');
        return b.toString();
    }

    private static void esperarEvento(Sesion s, String evento, long ms) throws Exception {
        long fin = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < fin) {
            for (LineaDeTiempo.Fila f : s.linea.filas()) if (f.evento().equals(evento)) return;
            Thread.sleep(100);
        }
        throw new IllegalStateException("no apareció el evento " + evento + " en la línea de tiempo");
    }

    private void pintar(List<Orquestador.FilaProceso> ps, List<Orquestador.FilaNodo> ns) {
        int sel = tablaProcesos.getSelectedRow();
        modeloProcesos.setRowCount(0);
        for (Orquestador.FilaProceso p : ps)
            modeloProcesos.addRow(new Object[] {p.pc(), p.rol(), p.pid() == 0 ? "-" : String.valueOf(p.pid()),
                p.pid() == 0 ? "-" : String.valueOf(p.segundos()), String.format(Locale.ROOT, "%.1f", p.cpu()),
                String.format(Locale.ROOT, "%.1f", p.ramBytes() / 1048576.0), p.estado()});
        if (sel >= 0 && sel < modeloProcesos.getRowCount()) tablaProcesos.setRowSelectionInterval(sel, sel);
        modeloNodos.setRowCount(0);
        for (Orquestador.FilaNodo f : ns) {
            EstadoNodo e = f.estado();
            if (e == null) {
                modeloNodos.addRow(new Object[] {f.nodo().id(), f.nodo().pc(), "sin respuesta", "", "", "", "", "", ""});
            } else {
                modeloNodos.addRow(new Object[] {e.idNodo(), f.nodo().pc(), e.activo() ? "activo" : "arrancando",
                    e.rol() == 2 ? "LÍDER" : e.rol() == 1 ? "candidato" : "seguidor", e.epoca(), e.idLider(),
                    e.indiceConfirmado(), e.ultimoIndice(), e.hashHex().length() > 16 ? e.hashHex().substring(0, 16) + "…" : e.hashHex()});
            }
        }
    }
}
