package mainserver.pasarela;

import mainserver.config.ClusterConfig;

import java.nio.file.Path;

/**
 * Arranque de la pasarela web (docs/pasarela-web.md §1):
 * {@code java -cp <clases> mainserver.pasarela.Main --config <archivo> --port <puerto> --static <carpeta> [--bind <dirección>]}.
 */
public final class Main {
    private Main() {}

    private static final String USO =
            "uso: mainserver.pasarela.Main --config <archivo> --port <puerto> --static <carpeta> [--bind <dirección>]";

    public static void main(String[] args) throws Exception {
        String config = null, port = null, estatica = null, bind = "127.0.0.1";
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--") || i + 1 >= args.length) fallar("argumento inválido: " + a);
            String v = args[++i];
            switch (a) {
                case "--config": config = v; break;
                case "--port": port = v; break;
                case "--static": estatica = v; break;
                case "--bind": bind = v; break;
                default: fallar("opción desconocida: " + a);
            }
        }
        if (config == null || port == null || estatica == null) fallar("faltan --config, --port o --static");
        int p = 0;
        try {
            p = Integer.parseInt(port);
            if (p < 0 || p > 65535) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            fallar("--port inválido: " + port);
        }
        Pasarela pasarela;
        try {
            pasarela = new Pasarela(ClusterConfig.load(Path.of(config)), p, Path.of(estatica), bind);
        } catch (java.io.IOException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
            return;
        }
        pasarela.iniciar();
        System.out.println("pasarela escuchando en http://" + bind + ":" + pasarela.puerto() + "/ (estático: " + estatica + ")");
    }

    private static void fallar(String msg) {
        System.err.println(msg);
        System.err.println(USO);
        System.exit(2);
    }
}
