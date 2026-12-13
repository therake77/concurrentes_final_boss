package consola;

import consola.agente.Agente;
import consola.agente.ConfigAgente;
import consola.agente.ErrorAgente;
import consola.agente.GestorProcesos;
import consola.agente.Plantilla;
import consola.central.ConexionAgente;
import consola.central.Consola;
import consola.central.ErrorRemoto;
import consola.protocolo.Mensaje;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** Plantillas, lista blanca, ciclo de vida de procesos y saludo con token. Usa {@link ProcesoFicticio}. */
final class PruebasAgente {
    private PruebasAgente() {}

    static Properties props(Path datos, String token, int puerto) {
        Properties p = new Properties();
        p.setProperty("agente.id", "pcT");
        p.setProperty("agente.token", token);
        p.setProperty("consola.host", "127.0.0.1");
        p.setProperty("consola.puerto", String.valueOf(puerto));
        p.setProperty("agente.datos", datos.toString().replace('\\', '/'));
        p.setProperty("agente.stop.timeout_ms", "3000");
        p.setProperty("var.cp", System.getProperty("java.class.path").replace('\\', '/'));
        p.setProperty("rol.fict.cmd", "{java} -cp {cp} consola.ProcesoFicticio");
        p.setProperty("rol.conargs.cmd", "{java} -cp {cp} consola.ProcesoFicticio {args}");
        p.setProperty("rol.cae.cmd", "{java} -cp {cp} consola.ProcesoFicticio salir-ya");
        p.setProperty("rol.conalg.cmd", "{java} -cp {cp} consola.ProcesoFicticio --alg {algoritmo} --run {corrida}");
        return p;
    }

    static GestorProcesos gestor(Path datos) throws IOException {
        return new GestorProcesos(ConfigAgente.desde(props(datos, "t", 7900)));
    }

    static Mensaje.Proc proc(GestorProcesos g, String rol) {
        for (Mensaje.Proc p : g.estado()) if (p.rol().equals(rol)) return p;
        return null;
    }

    static void correr() {
        System.out.println("agente");
        T.prueba("Plantilla: tokens con comillas y marcadores", () -> {
            Plantilla p = Plantilla.analizar("{java} -cp \"a b/c\" Main --x {algoritmo}", Set.of());
            List<String> r = p.expandir(Map.of("java", "J", "algoritmo", "vr", "sep", ";", "rol", "r", "pc", "p", "corrida", "c", "datos", "d"), List.of());
            T.igual("[J, -cp, a b/c, Main, --x, vr]", r, "expandida");
        });
        T.prueba("Plantilla: marcador desconocido y {args} dentro de un token se rechazan al cargar", () -> {
            T.lanza(IllegalArgumentException.class, () -> Plantilla.analizar("x {nada}", Set.of()), "desconocido");
            T.lanza(IllegalArgumentException.class, () -> Plantilla.analizar("x a{args}", Set.of()), "{args} pegado");
            T.lanza(IllegalArgumentException.class, () -> Plantilla.analizar("x \"abierta", Set.of()), "comilla sin cerrar");
            T.lanza(IllegalArgumentException.class, () -> Plantilla.analizar("   ", Set.of()), "vacía");
        });
        T.prueba("Plantilla: argumentos extra solo con {args}; un valor con ';' no inyecta nada", () -> {
            Plantilla sin = Plantilla.analizar("prog --a", Set.of());
            T.lanza(ErrorAgente.class, () -> sin.expandir(Map.of(), List.of("--b")), "sin {args}");
            Plantilla con = Plantilla.analizar("prog {args}", Set.of());
            T.igual("[prog, --b; rm -rf /, $(x)]", con.expandir(Map.of(), List.of("--b; rm -rf /", "$(x)")), "tokens intactos");
        });
        T.prueba("ConfigAgente: falta token, marcador desconocido, nombre de rol inválido", () -> {
            Properties p = props(Path.of("."), "t", 1);
            p.remove("agente.token");
            T.lanza(IOException.class, () -> ConfigAgente.desde(p), "sin token");
            Properties q = props(Path.of("."), "t", 1);
            q.setProperty("rol.malo.cmd", "x {noexiste}");
            T.lanza(IOException.class, () -> ConfigAgente.desde(q), "marcador");
            Properties r = props(Path.of("."), "t", 1);
            r.setProperty("rol.mal nombre.cmd", "x");
            T.lanza(IOException.class, () -> ConfigAgente.desde(r), "rol inválido");
        });
        T.prueba("lista blanca: un rol que no está en el archivo nunca se lanza (41)", () -> {
            Path datos = Files.createTempDirectory("agtest-lb");
            GestorProcesos g = gestor(datos);
            for (String malo : new String[] {"bash", "cmd", "../fict", "fict ", "FICT", "", "rol.fict"}) {
                try {
                    g.iniciar(malo, "vr", "c1", List.of());
                    throw new AssertionError("«" + malo + "» no debía lanzarse");
                } catch (ErrorAgente e) {
                    T.igual(Mensaje.Error.ROL_NO_PERMITIDO, e.codigo, "código para «" + malo + "»");
                }
            }
            T.lanza(ErrorAgente.class, () -> g.matar("bash"), "matar fuera de la lista");
            T.lanza(ErrorAgente.class, () -> g.detener("bash"), "detener fuera de la lista");
            T.lanza(ErrorAgente.class, () -> g.reiniciar("bash"), "reiniciar fuera de la lista");
            T.lanza(ErrorAgente.class, () -> g.logs("bash", 5), "logs fuera de la lista");
            T.igual("[]", g.estado(), "no se creó ningún proceso");
            T.igual("[cae, conalg, conargs, fict]", g.rolesPermitidos(), "lista blanca");
        });
        T.prueba("validación de corrida, algoritmo y argumentos", () -> {
            Path datos = Files.createTempDirectory("agtest-val");
            GestorProcesos g = gestor(datos);
            for (String c : new String[] {"", "..", ".", "a/b", "a\\b", "x y", "../x"})
                T.lanza(ErrorAgente.class, () -> g.iniciar("fict", "vr", c, List.of()), "corrida «" + c + "»");
            T.lanza(ErrorAgente.class, () -> g.iniciar("fict", "VR;x", "c1", List.of()), "algoritmo inválido");
            T.lanza(ErrorAgente.class, () -> g.iniciar("fict", "vr", "c1", List.of("--extra")), "args en rol sin {args}");
            T.lanza(ErrorAgente.class, () -> g.iniciar("conalg", "", "c1", List.of()), "rol que necesita algoritmo");
            T.igual("[]", g.estado(), "nada se lanzó");
        });
        T.prueba("ciclo de vida: iniciar, estado, logs, ya corre (43), matar, reiniciar, detener", () -> {
            Path datos = Files.createTempDirectory("agtest-vida");
            GestorProcesos g = gestor(datos);
            g.iniciar("conargs", "vr", "c1", List.of("uno", "dos"));
            T.esperar(() -> g.estado().size() == 1 && g.estado().get(0).corriendo(), 3000, "proceso corriendo");
            Mensaje.Proc p = proc(g, "conargs");
            T.verdad(p.pid() > 0, "pid");
            try {
                g.iniciar("conargs", "vr", "c1", List.of());
                throw new AssertionError("debía fallar");
            } catch (ErrorAgente e) {
                T.igual(Mensaje.Error.YA_EN_EJECUCION, e.codigo, "ya corre");
            }
            T.esperar(() -> {
                try {
                    return g.logs("conargs", 100).stream().anyMatch(l -> l.startsWith("salida 2")) && g.logs("conargs", 100).stream().anyMatch(l -> l.startsWith("error 2"));
                } catch (ErrorAgente e) {
                    return false;
                }
            }, 5000, "líneas de stdout y stderr en el búfer");
            T.verdad(g.logs("conargs", 100).contains("listo uno,dos"), "argumentos extra llegaron al proceso");
            T.igual(3, g.logs("conargs", 3).size(), "últimas 3 líneas");
            T.verdad(Files.readString(datos.resolve("c1").resolve("logs").resolve("conargs.log")).contains("listo uno,dos"), "archivo de log");
            g.matar("conargs");
            T.verdad(!proc(g, "conargs").corriendo(), "muerto");
            T.lanza(ErrorAgente.class, () -> g.matar("conargs"), "matar a uno ya muerto");
            g.reiniciar("conargs");
            T.esperar(() -> proc(g, "conargs").corriendo(), 3000, "reiniciado");
            T.verdad(proc(g, "conargs").pid() != p.pid(), "otro pid");
            g.detener("conargs");
            T.verdad(!proc(g, "conargs").corriendo(), "detenido");
            T.lanza(ErrorAgente.class, () -> g.detener("conargs"), "detener a uno ya detenido");
        });
        T.prueba("un proceso que muere al arrancar da ERROR 45 con su salida", () -> {
            Path datos = Files.createTempDirectory("agtest-cae");
            GestorProcesos g = gestor(datos);
            try {
                g.iniciar("cae", "vr", "c1", List.of());
                throw new AssertionError("debía fallar");
            } catch (ErrorAgente e) {
                T.igual(Mensaje.Error.FALLO_LANZAR, e.codigo, "código");
                T.verdad(e.getMessage().contains("código 3") && e.getMessage().contains("me voy"), "mensaje: " + e.getMessage());
            }
        });
        T.prueba("CPU y RAM de un proceso vivo (límite: RAM solo si el SO la entrega)", () -> {
            Path datos = Files.createTempDirectory("agtest-rec");
            GestorProcesos g = gestor(datos);
            g.iniciar("fict", "vr", "c1", List.of());
            T.esperar(() -> proc(g, "fict").ramBytes() > 0, 8000, "RAM medida");
            T.verdad(proc(g, "fict").ramBytes() > 10_000_000, "una JVM ocupa más de 10 MB");
            g.matar("fict");
        });
        T.prueba("Agente + Consola: token incorrecto se rechaza; token bueno entra y obedece", () -> {
            Path datos = Files.createTempDirectory("agtest-red");
            List<String> mensajes = new CopyOnWriteArrayList<>();
            try (Consola consola = new Consola(0, "secreto", mensajes::add)) {
                consola.iniciar();
                Agente malo = new Agente(ConfigAgente.desde(props(datos, "otro", consola.puerto())), m -> { });
                malo.iniciar();
                T.esperar(() -> mensajes.stream().anyMatch(m -> m.contains("token inválido")), 5000, "la consola rechaza el token");
                T.verdad(consola.agentes().isEmpty(), "no se registró");
                T.verdad(!malo.conectado(), "el agente no quedó conectado");
                malo.cerrar();

                Agente bueno = new Agente(ConfigAgente.desde(props(datos, "secreto", consola.puerto())), m -> { });
                bueno.iniciar();
                T.verdad(consola.esperarAgentes(List.of("pcT"), 5000).isEmpty(), "el agente bueno entra");
                ConexionAgente c = consola.agente("pcT");
                T.igual("[cae, conalg, conargs, fict]", c.roles, "lista blanca en el HELLO");
                // un rol fuera de la lista blanca: ERROR 41 por el cable, y nada se lanza
                try {
                    c.pedirYEsperar(id -> new Mensaje.Start(id, "bash", "vr", "c1", List.of("-c", "touch x")), 5000);
                    throw new AssertionError("debía rechazarse");
                } catch (ErrorRemoto e) {
                    T.igual(Mensaje.Error.ROL_NO_PERMITIDO, e.codigo, "ERROR 41");
                }
                c.pedirYEsperar(id -> new Mensaje.Start(id, "fict", "vr", "c1", List.of()), 10_000);
                Mensaje.StatusResp st = (Mensaje.StatusResp) c.pedirYEsperar(Mensaje.Status::new, 5000);
                T.igual(1, st.procesos().size(), "un proceso");
                T.verdad(st.procesos().get(0).corriendo(), "corriendo");
                T.esperar(() -> {
                    try {
                        return ((Mensaje.LogsResp) c.pedirYEsperar(id -> new Mensaje.Logs(id, "fict", 5), 5000)).lineas().size() > 0;
                    } catch (IOException e) {
                        return false;
                    }
                }, 5000, "AG_LOGS devuelve líneas");
                c.pedirYEsperar(id -> new Mensaje.Kill(id, "fict"), 10_000);
                Mensaje.StatusResp st2 = (Mensaje.StatusResp) c.pedirYEsperar(Mensaje.Status::new, 5000);
                T.verdad(!st2.procesos().get(0).corriendo(), "muerto tras AG_KILL");
                bueno.cerrar();
            }
        });
        T.prueba("el agente reconecta si la consola cae y vuelve", () -> {
            Path datos = Files.createTempDirectory("agtest-reco");
            java.net.ServerSocket reservado = new java.net.ServerSocket(0);
            int puerto = reservado.getLocalPort();
            reservado.close();
            Agente a = new Agente(ConfigAgente.desde(props(datos, "s", puerto)), m -> { });
            a.iniciar();
            try {
                Consola c1 = new Consola(puerto, "s", m -> { });
                c1.iniciar();
                T.verdad(c1.esperarAgentes(List.of("pcT"), 8000).isEmpty(), "primera conexión");
                c1.close();
                Thread.sleep(300);
                Consola c2 = new Consola(puerto, "s", m -> { });
                c2.iniciar();
                T.verdad(c2.esperarAgentes(List.of("pcT"), 15_000).isEmpty(), "reconexión");
                c2.close();
            } finally {
                a.cerrar();
            }
        });
    }
}
