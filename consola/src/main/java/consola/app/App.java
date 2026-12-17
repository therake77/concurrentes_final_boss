package consola.app;

import consola.agente.Agente;
import consola.agente.ConfigAgente;
import consola.central.Despliegue;
import consola.central.VentanaConsola;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Properties;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Consola de despliegue: una sola aplicación con dos modos que se eligen en la ventana.
 *
 * <ul>
 *   <li><b>Líder</b>: abre la consola (arrancar por etapas, matar líder, procesos, logs) y corre su propio agente.
 *   <li><b>Suplente</b>: corre el agente de su PC, conectado a la líder, y muestra su estado; espera órdenes.
 * </ul>
 *
 * <p>Ambos leen el mismo archivo de red (ver {@link Red}). Uso, desde la raíz del repositorio:
 * {@code java -cp consola/build/classes consola.app.App [archivo-de-red]} (o {@code consola/app.sh}, {@code app.bat}).
 *
 * <p>Hilos: el EDT de Swing (toda la interfaz); los del {@link Agente} (conexión, comandos, muestreo); un
 * {@code javax.swing.Timer} que refresca el estado del suplente en el EDT. El registro del suplente se añade al área de
 * texto con {@code invokeLater}, así que solo el EDT toca componentes.
 */
public final class App {
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final Path raiz;
    private final JFrame ventana = new JFrame("Consola de despliegue");
    private final JTextField archivo = new JTextField(36);
    private final JLabel deteccion = new JLabel(" ");
    private final JRadioButton lider = new JRadioButton("Líder: maneja el despliegue");
    private final JRadioButton suplente = new JRadioButton("Suplente: espera órdenes de la líder");

    private App(Path raiz, String inicial) {
        this.raiz = raiz;
        archivo.setText(inicial);
    }

    /**
     * {@code App [archivo-de-red] [--modo lider|suplente] [--sin-ventana]}. Con {@code --modo} arranca sin esperar el
     * clic; con {@code --sin-ventana} (o sin entorno gráfico) el suplente corre solo el agente y escribe en la salida.
     */
    public static void main(String[] args) throws Exception {
        Path raiz = Path.of("").toAbsolutePath();
        String inicial = "config/cluster.properties", modo = null;
        boolean sinVentana = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--modo" -> modo = args[++i];
                case "--sin-ventana" -> sinVentana = true;
                default -> inicial = args[i];
            }
        }
        if (modo != null && !modo.equals("lider") && !modo.equals("suplente")) {
            System.err.println("--modo debe ser lider o suplente");
            System.exit(2);
        }
        if (java.awt.GraphicsEnvironment.isHeadless()) sinVentana = true;
        if (sinVentana) {
            if (!"suplente".equals(modo)) {
                System.err.println("sin ventana solo se puede correr como suplente (--modo suplente)");
                System.exit(2);
            }
            suplenteSinVentana(raiz, inicial);
            return;
        }
        String m = modo, f = inicial;
        SwingUtilities.invokeLater(() -> {
            App app = new App(raiz, f);
            app.mostrar();
            if (m != null) {
                (m.equals("lider") ? app.lider : app.suplente).setSelected(true);
                app.iniciar();
            }
        });
    }

    private static void suplenteSinVentana(Path raiz, String archivo) throws Exception {
        Path f = Path.of(archivo);
        Red r = Red.cargar(f.isAbsolute() ? f : raiz.resolve(f), raiz);
        if (r.yo == 0) throw new IOException("ninguna IP de " + archivo + " es de esta PC");
        if (r.yo == r.lider) throw new IOException("esta PC es la líder (consola.lider=" + r.lider + ")");
        Path gen = raiz.resolve("data/consola/red");
        Files.createDirectories(gen);
        Properties pa = r.agente(r.yo);
        guardar(pa, gen.resolve("agente-pc" + r.yo + ".properties"));
        Agente a = new Agente(ConfigAgente.desde(pa), m -> System.out.println(LocalTime.now().format(HORA) + " " + m));
        Runtime.getRuntime().addShutdownHook(new Thread(a::cerrar, "cierre-agente"));
        System.out.println("suplente PC " + r.yo + " (" + r.ip(r.yo) + "), sin ventana; líder " + r.ip(r.lider)
                + ":7900; roles " + a.gestor().rolesPermitidos());
        a.iniciar();
        a.esperar();
    }

    private void mostrar() {
        ButtonGroup g = new ButtonGroup();
        g.add(lider);
        g.add(suplente);
        JButton elegir = new JButton("…");
        elegir.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(raiz.resolve("config").toFile());
            if (fc.showOpenDialog(ventana) == JFileChooser.APPROVE_OPTION) {
                archivo.setText(fc.getSelectedFile().getPath());
                detectar();
            }
        });
        archivo.addActionListener(e -> detectar());
        JButton iniciar = new JButton("Iniciar");
        iniciar.addActionListener(e -> iniciar());

        JPanel fila = new JPanel(new FlowLayout(FlowLayout.LEFT));
        fila.add(new JLabel("Archivo de red:"));
        fila.add(archivo);
        fila.add(elegir);
        JPanel modos = new JPanel(new GridLayout(0, 1));
        modos.setBorder(BorderFactory.createTitledBorder("Modo"));
        modos.add(lider);
        modos.add(suplente);
        JPanel centro = new JPanel(new BorderLayout(4, 4));
        centro.add(deteccion, BorderLayout.NORTH);
        centro.add(modos, BorderLayout.CENTER);
        JPanel abajo = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        abajo.add(iniciar);
        JPanel todo = new JPanel(new BorderLayout(6, 6));
        todo.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        todo.add(fila, BorderLayout.NORTH);
        todo.add(centro, BorderLayout.CENTER);
        todo.add(abajo, BorderLayout.SOUTH);
        ventana.setContentPane(todo);
        ventana.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        ventana.getRootPane().setDefaultButton(iniciar);
        detectar();
        ventana.pack();
        ventana.setLocationRelativeTo(null);
        ventana.setVisible(true);
    }

    private Path rutaArchivo() {
        Path p = Path.of(archivo.getText().trim());
        return p.isAbsolute() ? p : raiz.resolve(p);
    }

    /** Lee el archivo y propone el modo: líder si esta PC es la de {@code consola.lider}. */
    private Red detectar() {
        try {
            Red r = Red.cargar(rutaArchivo(), raiz);
            if (r.yo == 0) {
                deteccion.setText("Esta PC no aparece en el archivo (IP no encontrada en node.<id>).");
            } else {
                deteccion.setText("Esta PC es la " + r.yo + " (" + r.ip(r.yo) + "); la líder es la " + r.lider
                        + " (" + r.ip(r.lider) + ").");
                (r.yo == r.lider ? lider : suplente).setSelected(true);
            }
            return r;
        } catch (IOException | RuntimeException e) {
            deteccion.setText("No se pudo leer el archivo: " + e.getMessage());
            return null;
        }
    }

    private void iniciar() {
        Red r = detectar();
        if (r == null || r.yo == 0) {
            error("Elija un archivo de red válido que incluya la IP de esta PC.");
            return;
        }
        if (!lider.isSelected() && !suplente.isSelected()) {
            error("Elija Líder o Suplente.");
            return;
        }
        if (lider.isSelected() && r.yo != r.lider) {
            error("Esta PC es la " + r.yo + " y el archivo dice consola.lider=" + r.lider + ".");
            return;
        }
        if (suplente.isSelected() && r.yo == r.lider) {
            error("Esta PC es la líder según el archivo (consola.lider=" + r.lider + ").");
            return;
        }
        try {
            Path gen = raiz.resolve("data/consola/red");
            Files.createDirectories(gen);
            Properties pa = r.agente(r.yo);
            guardar(pa, gen.resolve("agente-pc" + r.yo + ".properties"));
            if (lider.isSelected()) modoLider(r, pa, gen);
            else modoSuplente(r, pa);
        } catch (IOException | RuntimeException e) {
            error("No se pudo iniciar: " + e.getMessage());
        }
    }

    private void modoLider(Red r, Properties pa, Path gen) throws IOException {
        Properties pd = r.despliegue();
        guardar(pd, gen.resolve("despliegue.properties"));
        Despliegue d = Despliegue.desde(pd, r.archivo.getParent());
        VentanaConsola v = new VentanaConsola(raiz.resolve("data/consola").toString(), -1);
        v.usar(d, true);
        v.mostrar();
        // Su propio agente, después de que la consola escucha (si no, reintenta solo).
        Agente a = new Agente(ConfigAgente.desde(pa), m -> System.out.println(LocalTime.now().format(HORA) + " [agente] " + m));
        Runtime.getRuntime().addShutdownHook(new Thread(a::cerrar, "cierre-agente"));
        a.iniciar();
        ventana.dispose();
    }

    private void modoSuplente(Red r, Properties pa) throws IOException {
        JTextArea log = new JTextArea(18, 70);
        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        ConfigAgente cfg = ConfigAgente.desde(pa);
        Agente a = new Agente(cfg, m -> SwingUtilities.invokeLater(() -> {
            log.append(LocalTime.now().format(HORA) + "  " + m + "\n");
            log.setCaretPosition(log.getDocument().getLength());
        }));
        Runtime.getRuntime().addShutdownHook(new Thread(a::cerrar, "cierre-agente"));

        JLabel estado = new JLabel();
        estado.setFont(estado.getFont().deriveFont(Font.BOLD, 15f));
        JLabel info = new JLabel("PC " + r.yo + " (" + r.ip(r.yo) + ")   líder: " + r.ip(r.lider) + ":7900   roles: "
                + a.gestor().rolesPermitidos());
        JPanel arriba = new JPanel(new GridLayout(0, 1));
        arriba.add(estado);
        arriba.add(info);
        JPanel todo = new JPanel(new BorderLayout(6, 6));
        todo.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        todo.add(arriba, BorderLayout.NORTH);
        todo.add(new JScrollPane(log), BorderLayout.CENTER);
        todo.add(new JLabel("Cerrar esta ventana detiene el agente y los procesos que lanzó."), BorderLayout.SOUTH);
        ventana.setTitle("Suplente PC " + r.yo);
        ventana.setContentPane(todo);
        new Timer(1000, e -> estado.setText(a.conectado()
                ? "● Conectado a la líder: esperando órdenes"
                : "○ Buscando a la líder en " + r.ip(r.lider) + ":7900…")).start();
        estado.setText("○ Buscando a la líder en " + r.ip(r.lider) + ":7900…");
        ventana.pack();
        ventana.setLocationRelativeTo(null);
        a.iniciar();
    }

    private static void guardar(Properties p, Path f) throws IOException {
        try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8)) {
            p.store(w, "Generado por la consola desde el archivo de red. No editar: se regenera al iniciar.");
        }
    }

    private void error(String m) {
        JOptionPane.showMessageDialog(ventana, m, "Consola de despliegue", JOptionPane.ERROR_MESSAGE);
    }
}
