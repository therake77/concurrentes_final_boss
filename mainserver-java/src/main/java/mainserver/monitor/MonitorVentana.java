package mainserver.monitor;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.AbstractTableModel;
import mainserver.camaras.EstadoCamara;
import mainserver.reconocimiento.VistaCamaras;

/**
 * Ventana del monitor de una instancia (D-36, D-29), con dos pestañas:
 *
 * <ul>
 *   <li><b>Log:</b> las entradas a medida que se aplican (índice, tipo, resumen, origen y resultado) y el estado del
 *       nodo (rol, líder, índice confirmado, {@code hashHistorial}). Es el "monitor de los workers n" donde se ven
 *       los registros manuales.
 *   <li><b>Video:</b> el último frame de cada cámara de la instancia con las cajas y los nombres; verde = persona
 *       reconocida, rojo = desconocido, gris = sin nombre (sin modelo o IA no disponible). Borde grueso = la caja
 *       produjo una {@code DETECTION}.
 * </ul>
 *
 * <p><b>Hilos:</b> el de eventos de Swing, con un {@link Timer} de 200 ms que vacía la cola de entradas y repinta;
 * el aplicador solo encola. Los JPEG se decodifican en el hilo de Swing solo cuando cambia el frame de una cámara.
 * <b>Candados:</b> ninguno; la cola es concurrente y el resto lo toca solo el hilo de Swing.
 */
public final class MonitorVentana {
  private static final int MAX_FILAS = 5000;

  private final Fuente fuente;
  private final ConcurrentLinkedQueue<Fuente.Entrada> cola = new ConcurrentLinkedQueue<>();
  private final List<String[]> filas = new ArrayList<>();
  private final ModeloTabla modelo = new ModeloTabla();
  private JLabel estado;
  private JPanel video;
  private final Map<Integer, PanelCamara> paneles = new HashMap<>();

  public MonitorVentana(Fuente fuente) {
    this.fuente = fuente;
  }

  public void iniciar() {
    cola.addAll(fuente.recientes(200));
    fuente.alAplicar(cola::add);
    SwingUtilities.invokeLater(this::armar);
  }

  private void armar() {
    JFrame f = new JFrame("MainServer " + fuente.idInstancia());
    // Cerrar la ventana es detener la instancia (como Ctrl+C), pero se pregunta antes: la ventana es solo la vista de
    // un nodo que sigue en el clúster.
    f.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
    f.addWindowListener(new java.awt.event.WindowAdapter() {
      @Override
      public void windowClosing(java.awt.event.WindowEvent e) {
        int r = JOptionPane.showConfirmDialog(f,
            "¿Detener la instancia " + fuente.idInstancia() + "? Las demás siguen; sus cámaras pasan a otra instancia.",
            "Cerrar MainServer " + fuente.idInstancia(), JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (r == JOptionPane.YES_OPTION) System.exit(0);
      }
    });
    JTabbedPane tabs = new JTabbedPane();

    JPanel log = new JPanel(new BorderLayout());
    estado = new JLabel(" ");
    estado.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
    log.add(estado, BorderLayout.NORTH);
    JTable tabla = new JTable(modelo);
    tabla.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
    int[] anchos = {70, 120, 520, 220, 150};
    for (int i = 0; i < anchos.length; i++) {
      tabla.getColumnModel().getColumn(i).setPreferredWidth(anchos[i]);
    }
    log.add(new JScrollPane(tabla), BorderLayout.CENTER);
    tabs.addTab("Log", log);

    video = new JPanel(new GridLayout(0, 2, 6, 6));
    tabs.addTab("Video", new JScrollPane(video));

    f.add(tabs);
    f.setSize(1100, 700);
    f.setVisible(true);
    new Timer(200, e -> refrescar(tabla)).start();
  }

  private void refrescar(JTable tabla) {
    boolean nuevas = false;
    Fuente.Entrada e;
    while ((e = cola.poll()) != null) {
      ResumenEntrada.Texto t = ResumenEntrada.resumir(e.bytes(), e.resultado(), fuente::nombre,
          fuente::nombreCamara);
      filas.add(new String[] {String.valueOf(e.indice()), t.tipo(), t.resumen(), t.origen(), t.resultado()});
      nuevas = true;
    }
    if (filas.size() > MAX_FILAS) {
      filas.subList(0, filas.size() - MAX_FILAS).clear();
    }
    if (nuevas) {
      modelo.fireTableDataChanged();
      tabla.scrollRectToVisible(tabla.getCellRect(filas.size() - 1, 0, true));
    }
    estado.setText(fuente.estadoNodo());
    refrescarVideo();
  }

  private void refrescarVideo() {
    Map<Integer, EstadoCamara> estados = new HashMap<>();
    for (EstadoCamara ec : fuente.camaras()) {
      estados.put(ec.camara(), ec);
    }
    boolean cambio = false;
    for (Integer cam : new ArrayList<>(paneles.keySet())) {
      if (!estados.containsKey(cam)) {
        video.remove(paneles.remove(cam));
        cambio = true;
      }
    }
    for (VistaCamaras.Fotograma fg : fuente.fotogramas()) {
      PanelCamara p = paneles.get(fg.camara());
      if (p == null) {
        p = new PanelCamara();
        paneles.put(fg.camara(), p);
        video.add(p);
        cambio = true;
      }
      p.mostrar(fg, estados.get(fg.camara()), fuente.nombreCamara(fg.camara()));
    }
    if (cambio) {
      video.revalidate();
    }
    video.repaint();
  }

  private final class ModeloTabla extends AbstractTableModel {
    private static final long serialVersionUID = 1L;
    private final String[] columnas = {"índice", "tipo", "resumen", "origen", "resultado"};

    @Override
    public int getRowCount() {
      return filas.size();
    }

    @Override
    public int getColumnCount() {
      return columnas.length;
    }

    @Override
    public String getColumnName(int c) {
      return columnas[c];
    }

    @Override
    public Object getValueAt(int r, int c) {
      return filas.get(r)[c];
    }
  }

  /** Un frame con sus cajas. Solo lo toca el hilo de Swing. */
  private static final class PanelCamara extends JPanel {
    private static final long serialVersionUID = 1L;
    private transient VistaCamaras.Fotograma fotograma;
    private transient BufferedImage imagen;
    private transient EstadoCamara estado;
    private String nombre;

    PanelCamara() {
      setPreferredSize(new Dimension(520, 420));
      setBackground(Color.DARK_GRAY);
    }

    void mostrar(VistaCamaras.Fotograma fg, EstadoCamara ec, String nombreCamara) {
      if (fg != fotograma) {
        fotograma = fg;
        try {
          BufferedImage img = ImageIO.read(new ByteArrayInputStream(fg.jpeg()));
          if (img != null) {
            imagen = img;
          }
        } catch (IOException e) {
          // se mantiene el anterior
        }
      }
      estado = ec;
      nombre = nombreCamara;
    }

    @Override
    protected void paintComponent(Graphics g0) {
      super.paintComponent(g0);
      Graphics2D g = (Graphics2D) g0;
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      VistaCamaras.Fotograma fg = fotograma;
      if (fg == null) {
        return;
      }
      int w = getWidth();
      int h = getHeight() - 36;
      double escala = imagen == null ? 1 : Math.min((double) w / imagen.getWidth(), (double) h / imagen.getHeight());
      if (imagen != null) {
        g.drawImage(imagen, 0, 0, (int) (imagen.getWidth() * escala), (int) (imagen.getHeight() * escala), null);
      }
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
      for (VistaCamaras.Caja c : fg.cajas()) {
        Color color = Float.isNaN(c.similitud()) ? Color.LIGHT_GRAY : c.personaId() != 0 ? Color.GREEN : Color.RED;
        g.setColor(color);
        g.setStroke(new BasicStroke(c.evento() ? 4f : 2f));
        int x = (int) (c.x() * escala);
        int y = (int) (c.y() * escala);
        g.drawRect(x, y, (int) (c.ancho() * escala), (int) (c.alto() * escala));
        String txt = Float.isNaN(c.similitud()) ? "?" : (c.personaId() != 0 ? c.nombre() : "desconocido")
            + String.format(Locale.ROOT, " %.2f", c.similitud());
        g.drawString(txt, x, Math.max(12, y - 4));
      }
      g.setColor(Color.WHITE);
      g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
      String linea1 = "cámara " + fg.camara() + (nombre != null ? " «" + nombre + "»" : "")
          + (estado != null ? "  " + estado.conexion() : "");
      String linea2 = fg.nota() != null ? fg.nota()
          : estado != null ? "procesados " + estado.framesProcesados() + ", descartados " + estado.framesDescartados()
          : "";
      g.drawString(linea1, 4, getHeight() - 20);
      g.drawString(linea2, 4, getHeight() - 6);
    }
  }
}
