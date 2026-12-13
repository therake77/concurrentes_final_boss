package consola.central;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.swing.SwingUtilities;

/**
 * Punto de entrada de la consola:
 * <pre>
 *   consola cli [opciones] [comando ...]      línea de comandos (ver {@link Cli})
 *   consola gui [--despliegue f] [--datos d] [--puerto n] [--prueba-humo]
 * </pre>
 */
public final class ConsolaMain {
    private ConsolaMain() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 0) uso();
        List<String> rest = new ArrayList<>(Arrays.asList(args).subList(1, args.length));
        switch (args[0]) {
            case "cli" -> {
                int codigo;
                try {
                    codigo = new Cli(System.out, System.err).ejecutar(rest);
                } catch (Exception e) {
                    System.err.println("error: " + e.getMessage());
                    codigo = e instanceof IllegalArgumentException ? 2 : 1;
                }
                System.out.flush();
                System.exit(codigo);
            }
            case "gui" -> gui(rest);
            default -> uso();
        }
    }

    private static void gui(List<String> args) throws Exception {
        String despliegue = null, datos = "data/consola";
        int puerto = -1;
        boolean humo = false, humoCompleto = false;
        for (int i = 0; i < args.size(); i++) {
            switch (args.get(i)) {
                case "--despliegue" -> despliegue = args.get(++i);
                case "--datos" -> datos = args.get(++i);
                case "--puerto" -> puerto = Integer.parseInt(args.get(++i));
                case "--prueba-humo" -> humo = true;
                case "--prueba-humo-completa" -> humoCompleto = true;
                default -> uso();
            }
        }
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("este equipo no tiene entorno gráfico: use «consola cli»");
            System.exit(1);
        }
        VentanaConsola v = new VentanaConsola(datos, puerto);
        if (despliegue != null) v.usar(Despliegue.cargar(Path.of(despliegue)), true);
        SwingUtilities.invokeAndWait(v::mostrar);
        if (humoCompleto) {
            Thread.sleep(1500);
            System.out.print(v.humoCompleto());
            System.out.println("tablas procesos/nodos: " + v.refrescarSincrono());
            System.exit(0);
        }
        if (humo) {
            Thread.sleep(2500);
            System.out.println("GUI visible; tablas procesos/nodos: " + v.refrescarSincrono());
            System.out.println("ventana: " + v.ventana().getWidth() + "x" + v.ventana().getHeight() + " visible=" + v.ventana().isVisible());
            System.exit(0);
        }
    }

    private static void uso() {
        System.err.println("uso: consola cli [--despliegue f] [--datos d] [--puerto n] [--espera-agentes s] [--csv f] [comando ...]");
        System.err.println("     consola gui [--despliegue f] [--datos d] [--puerto n] [--prueba-humo | --prueba-humo-completa]");
        System.err.println("comandos: arrancar [despliegue] | estado [--verificar [--esperar s]] | matar-lider [--sin-sonda] [--relanzar] [--timeout s]");
        System.err.println("          detener-todo | proponer <n> | procesos | agentes | logs <pc> <rol> [n] | iniciar|detener|matar <pc> <rol>");
        System.exit(2);
    }
}
