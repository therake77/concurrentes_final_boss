package consola.agente;

import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** {@code java -cp <clases> consola.agente.AgenteMain --config <agente.properties>}. */
public final class AgenteMain {
    private AgenteMain() {}

    public static void main(String[] args) throws Exception {
        String config = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--config") && i + 1 < args.length) config = args[++i];
            else uso();
        }
        if (config == null) uso();
        final ConfigAgente cfg;
        try {
            cfg = ConfigAgente.cargar(Path.of(config));
        } catch (java.io.IOException e) {
            System.err.println("error de configuración: " + e.getMessage());
            System.exit(2);
            return;
        }
        DateTimeFormatter f = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
        Agente agente = new Agente(cfg, m -> System.out.println(LocalTime.now().format(f) + " [agente " + cfg.idPc + "] " + m));
        Runtime.getRuntime().addShutdownHook(new Thread(agente::cerrar, "cierre-agente"));
        System.out.println("agente " + cfg.idPc + " (" + cfg.so + "), roles permitidos: " + agente.gestor().rolesPermitidos()
                + "; consola " + cfg.consolaHost + ":" + cfg.consolaPuerto);
        agente.iniciar();
        agente.esperar();
    }

    private static void uso() {
        System.err.println("uso: consola.agente.AgenteMain --config <agente.properties>");
        System.exit(2);
    }
}
