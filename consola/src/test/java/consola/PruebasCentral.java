package consola;

import consola.agente.Agente;
import consola.agente.ConfigAgente;
import consola.central.Consola;
import consola.central.Despliegue;
import consola.central.LineaDeTiempo;
import consola.central.Orquestador;
import consola.central.SelectorLider;
import consola.protocolo.EstadoNodo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

/** Línea de tiempo CSV, selección de líder, despliegue y orquestación completa contra nodos y procesos de mentira. */
final class PruebasCentral {
    private PruebasCentral() {}

    static EstadoNodo estado(int id, int rol, int lider, int activo, long commit, String hash) {
        byte[] h = new byte[32];
        java.util.Arrays.fill(h, (byte) hash.charAt(0));
        return new EstadoNodo(id, "java", 2, "c1", activo, rol, 1, 0, lider, commit, commit, h);
    }

    static List<String> lineas(Path f) throws IOException {
        return Files.readAllLines(f, StandardCharsets.UTF_8);
    }

    static void correr() {
        System.out.println("central");
        T.prueba("CSV de la línea de tiempo: cabecera, filas, comillas y añadir sin repetir cabecera", () -> {
            Path dir = Files.createTempDirectory("lt");
            Path f = dir.resolve("sub").resolve("t.csv");
            try (LineaDeTiempo l = new LineaDeTiempo(f)) {
                l.registrar("kill_lider", 1000L, "2", "pc=pc2 rol=mainserver-2");
                l.registrar("lider_nuevo", 1450L, "3", "dice \"hola\", y coma\ny salto");
                l.registrar("etapa_lista", 1500L, null, null);
            }
            try (LineaDeTiempo l = new LineaDeTiempo(f)) {
                l.registrar("detener_todo", 9L, "", "fin");
            }
            List<String> ls = lineas(f);
            T.igual("evento,timestamp_ms,nodo,detalle", ls.get(0), "cabecera");
            T.igual("kill_lider,1000,2,pc=pc2 rol=mainserver-2", ls.get(1), "fila 1");
            T.igual("lider_nuevo,1450,3,\"dice \"\"hola\"\", y coma y salto\"", ls.get(2), "fila con comillas");
            T.igual("etapa_lista,1500,,", ls.get(3), "campos vacíos");
            T.igual("detener_todo,9,,fin", ls.get(4), "segunda apertura añade");
            T.igual(5, ls.size(), "una sola cabecera");
        });
        T.prueba("SelectorLider: rol 2, varios candidatos, mayoría, ninguno, líder nuevo", () -> {
            List<EstadoNodo> normal = List.of(estado(1, 2, 1, 1, 5, "a"), estado(2, 0, 1, 1, 5, "a"), estado(3, 0, 1, 1, 5, "a"));
            T.igual(1, SelectorLider.elegir(normal), "un solo líder");
            List<EstadoNodo> eleccion = List.of(estado(2, 0, 1, 1, 5, "a"), estado(3, 0, 1, 1, 5, "a"));
            T.igual(1, SelectorLider.elegir(eleccion), "nadie lidera: gana la mayoría que nombra a 1");
            T.igual(0, SelectorLider.liderNuevo(eleccion, 1), "el viejo ya no cuenta como nuevo");
            List<EstadoNodo> nuevo = List.of(estado(2, 2, 2, 1, 5, "a"), estado(3, 0, 1, 1, 5, "a"));
            T.igual(2, SelectorLider.liderNuevo(nuevo, 1), "líder nuevo");
            List<EstadoNodo> reposo = List.of(estado(2, 0, 3, 1, 5, "a"), estado(3, 0, 3, 1, 5, "a"), estado(4, 0, 3, 1, 5, "a"));
            T.igual(3, SelectorLider.liderNuevo(reposo, 2), "Tendermint en reposo: nadie es rol 2, la mayoría nombra al 3");
            List<EstadoNodo> sinMayoria = List.of(estado(2, 0, 3, 1, 5, "a"), estado(3, 0, 1, 1, 5, "a"), estado(4, 0, 1, 1, 5, "a"));
            T.igual(0, SelectorLider.liderNuevo(sinMayoria, 1), "un solo voto no es mayoría");
            List<EstadoNodo> dos =List.of(estado(1, 2, 1, 1, 9, "a"), estado(2, 2, 2, 1, 9, "a"), estado(3, 0, 2, 1, 9, "a"), estado(4, 0, 2, 1, 9, "a"));
            T.igual(2, SelectorLider.elegir(dos), "dos se creen líderes: gana el que nombran más");
            T.igual(0, SelectorLider.elegir(List.of(estado(1, 2, 1, 0, 0, "a"))), "un nodo arrancando no cuenta");
            T.igual(0, SelectorLider.elegir(List.of()), "sin nodos");
        });
        T.prueba("Despliegue: etapas, nodos, argumentos por rol y por PC, corrida auto", () -> {
            Path dir = Files.createTempDirectory("desp");
            Files.writeString(dir.resolve("cluster.properties"),
                    "node.1=10.0.0.1:7001:7101:7201\nnode.2=10.0.0.2:7002:7102:7202\n", StandardCharsets.UTF_8);
            Properties p = new Properties();
            p.setProperty("algoritmo", "tendermint");
            p.setProperty("token", "t");
            p.setProperty("cluster", dir.resolve("cluster.properties").toString().replace('\\', '/'));
            p.setProperty("pc.pc1.host", "10.0.0.1");
            p.setProperty("etapa.2.roles", "pc1:aiworker,pc2:aiworker");
            p.setProperty("etapa.2.espera", "pausa:1;puerto:pc1:7601");
            p.setProperty("etapa.1.nombre", "mainservers");
            p.setProperty("etapa.1.roles", "pc1:mainserver-1, pc2:mainserver-2");
            p.setProperty("etapa.1.espera", "mainservers-activos");
            p.setProperty("args.aiworker", "--a 1");
            p.setProperty("args.pc2.aiworker", "--b \"x y\"");
            Despliegue d = Despliegue.desde(p, null);
            T.verdad(d.corrida.startsWith("c"), "corrida auto: " + d.corrida);
            T.igual(2, d.etapas.size(), "etapas");
            T.igual(1, d.etapas.get(0).numero(), "ordenadas por número");
            T.igual("[pausa:1, puerto:pc1:7601]", d.etapas.get(1).esperas(), "esperas");
            T.igual("[--a, 1]", d.etapas.get(1).roles().get(0).args(), "args general");
            T.igual("[--b, x y]", d.etapas.get(1).roles().get(1).args(), "args por PC");
            T.igual(2, d.nodos.size(), "nodos");
            T.igual("pc2", d.nodo(2).pc(), "pc del nodo 2");
            T.igual("10.0.0.2", d.nodo(2).host(), "host del nodo 2");
            T.igual(7002, d.nodo(2).puertoClientes(), "puerto de clientes");
            T.igual("[pc1, pc2]", new ArrayList<>(d.pcs()), "pcs");
            Path guardado = dir.resolve("actual.properties");
            d.guardar(guardado);
            Properties q = new Properties();
            q.load(Files.newBufferedReader(guardado));
            Despliegue d2 = Despliegue.desde(q, null);
            T.igual(d.corrida, d2.corrida, "la corrida resuelta se conserva");
            T.igual("vr", d.con("vr", "otra").algoritmo, "con() cambia el algoritmo");
            Properties mal = new Properties();
            mal.putAll(p);
            mal.setProperty("algoritmo", "raft");
            T.lanza(IOException.class, () -> Despliegue.desde(mal, null), "algoritmo inválido");
            Properties mal2 = new Properties();
            mal2.putAll(p);
            mal2.setProperty("etapa.1.espera", "inventada");
            T.lanza(IOException.class, () -> Despliegue.desde(mal2, null), "espera desconocida");
        });
        T.prueba("Orquestador: arranque por etapas, estado, matar líder con CSV, detener todo", () -> {
            Path dir = Files.createTempDirectory("orq");
            try (NodoFalso n1 = new NodoFalso(1); NodoFalso n2 = new NodoFalso(2); Consola consola = new Consola(0, "tk", m -> { })) {
                n1.estado = 0;
                n2.estado = 0;
                consola.iniciar();
                Files.writeString(dir.resolve("cluster.properties"), "node.1=127.0.0.1:" + n1.puerto() + ":1:1\nnode.2=127.0.0.1:"
                        + n2.puerto() + ":1:1\n", StandardCharsets.UTF_8);
                Properties ap = PruebasAgente.props(dir.resolve("data"), "tk", consola.puerto());
                ap.setProperty("rol.ms-1.cmd", "{java} -cp {cp} consola.ProcesoFicticio");
                ap.setProperty("rol.ms-2.cmd", "{java} -cp {cp} consola.ProcesoFicticio");
                Agente agente = new Agente(ConfigAgente.desde(ap), m -> { });
                agente.iniciar();
                try {
                    Properties p = new Properties();
                    p.setProperty("algoritmo", "vr");
                    p.setProperty("corrida", "ctest");
                    p.setProperty("token", "tk");
                    p.setProperty("cluster", dir.resolve("cluster.properties").toString().replace('\\', '/'));
                    p.setProperty("mainserver.rol", "ms-{id}");
                    p.setProperty("etapa.1.nombre", "mainservers");
                    p.setProperty("etapa.1.roles", "pcT:ms-1,pcT:ms-2");
                    p.setProperty("etapa.1.espera", "mainservers-activos");
                    p.setProperty("etapa.1.timeout", "10");
                    p.setProperty("etapa.2.nombre", "otros");
                    p.setProperty("etapa.2.roles", "pcT:fict");
                    p.setProperty("etapa.2.espera", "pausa:0.1");
                    Despliegue d = Despliegue.desde(p, null);
                    Path csv = dir.resolve("t.csv");
                    List<String> mensajes = new CopyOnWriteArrayList<>();
                    try (LineaDeTiempo lt = new LineaDeTiempo(csv)) {
                        Orquestador o = new Orquestador(consola, d, lt, mensajes::add);
                        // los nodos de mentira se declaran activos recién a los 500 ms: la etapa 1 debe esperar
                        Thread activar = new Thread(() -> {
                            try {
                                Thread.sleep(500);
                            } catch (InterruptedException e) {
                                return;
                            }
                            n1.estado = 1;
                            n2.estado = 1;
                        });
                        activar.setDaemon(true);
                        long t0 = System.currentTimeMillis();
                        activar.start();
                        o.arrancar(10_000);
                        T.verdad(System.currentTimeMillis() - t0 >= 450, "la etapa 1 esperó a que los nodos estuvieran activos");
                        List<String> roles = new ArrayList<>();
                        for (Orquestador.FilaProceso f : o.procesos()) if (f.estado().equals("en ejecución")) roles.add(f.rol());
                        java.util.Collections.sort(roles);
                        T.igual("[fict, ms-1, ms-2]", roles, "procesos en ejecución");

                        n1.rol = 2;
                        n1.idLider = 1;
                        n2.idLider = 1;
                        n1.commit.set(40);
                        n2.commit.set(40);
                        String tabla = Orquestador.formatearEstado(o.estado());
                        T.verdad(tabla.contains("COINCIDEN") && tabla.contains("líder: nodo 1"), "tabla:\n" + tabla);
                        n2.hash = new byte[32];
                        java.util.Arrays.fill(n2.hash, (byte) 7);
                        T.verdad(Orquestador.formatearEstado(o.estado()).contains("DIVERGEN"), "hashes distintos");
                        n2.hash = new byte[32];

                        // "matar líder": al morir el proceso ms-1, el nodo de mentira 1 deja de responder y 300 ms
                        // después el 2 se vuelve líder; acepta SUBMIT 200 ms más tarde
                        n2.aceptaSubmit = false;
                        Thread muerte = new Thread(() -> {
                            try {
                                while (agente.gestor().estado().stream().noneMatch(x -> x.rol().equals("ms-1") && !x.corriendo()))
                                    Thread.sleep(10);
                                n1.cerrar();
                                Thread.sleep(300);
                                n2.rol = 2;
                                n2.idLider = 2;
                                n2.epoca = 2;
                                Thread.sleep(200);
                                n2.aceptaSubmit = true;
                            } catch (InterruptedException e) {
                                // fin
                            }
                        });
                        muerte.setDaemon(true);
                        muerte.start();
                        Orquestador.Resultado r = o.matarLider(new Orquestador.OpcionesMatar(true, false, 15_000));
                        T.igual(1, r.lider(), "líder muerto");
                        T.igual(2, r.liderNuevo(), "líder nuevo");
                        T.verdad(r.recuperacionLiderMs() >= 250 && r.recuperacionLiderMs() < 5000, "recuperación del líder " + r.recuperacionLiderMs());
                        T.verdad(r.recuperacionCommitMs() >= r.recuperacionLiderMs(), "el commit llega después del líder: " + r.recuperacionCommitMs());
                        T.igual(41L, n2.commit.get(), "la sonda confirmó una entrada");

                        o.detenerTodo();
                        for (Orquestador.FilaProceso f : o.procesos()) T.verdad(!f.estado().equals("en ejecución"), f.rol() + " sigue corriendo");
                    }
                    List<String> ls = lineas(csv);
                    List<String> eventos = new ArrayList<>();
                    for (String l : ls.subList(1, ls.size())) eventos.add(l.substring(0, l.indexOf(',')));
                    String orden = String.join(" ", eventos);
                    T.verdad(orden.matches("arranque etapa_inicio rol_iniciado rol_iniciado nodos_activos etapa_lista etapa_inicio rol_iniciado etapa_lista "
                            + "kill_enviado kill_lider lider_nuevo primer_commit recuperacion_lider_ms recuperacion_commit_ms detener_rol .*detener_todo"), "eventos: " + orden);
                } finally {
                    agente.cerrar();
                }
            }
        });
        T.prueba("Orquestador: arrancar falla y lo anota si falta un agente o un rol de la lista blanca", () -> {
            Path dir = Files.createTempDirectory("orq2");
            try (Consola consola = new Consola(0, "tk", m -> { })) {
                consola.iniciar();
                Files.writeString(dir.resolve("cluster.properties"), "node.1=127.0.0.1:1:1:1\n", StandardCharsets.UTF_8);
                Properties p = new Properties();
                p.setProperty("algoritmo", "vr");
                p.setProperty("corrida", "c2");
                p.setProperty("token", "tk");
                p.setProperty("cluster", dir.resolve("cluster.properties").toString().replace('\\', '/'));
                p.setProperty("etapa.1.roles", "pcT:fict,pcT:bash");
                Despliegue d = Despliegue.desde(p, null);
                try (LineaDeTiempo lt = new LineaDeTiempo(dir.resolve("t.csv"))) {
                    Orquestador o = new Orquestador(consola, d, lt, m -> { });
                    T.lanza(IOException.class, () -> o.arrancar(300), "falta el agente pcT");
                    Agente agente = new Agente(ConfigAgente.desde(PruebasAgente.props(dir.resolve("data"), "tk", consola.puerto())), m -> { });
                    agente.iniciar();
                    try {
                        T.verdad(consola.esperarAgentes(List.of("pcT"), 5000).isEmpty(), "agente conectado");
                        try {
                            o.arrancar(1000);
                            throw new AssertionError("debía fallar: «bash» no está en la lista blanca");
                        } catch (IOException e) {
                            T.verdad(e.getMessage().contains("lista blanca"), e.getMessage());
                        }
                        T.verdad(agente.gestor().estado().isEmpty(), "no se lanzó nada: se valida antes de enviar cualquier AG_START");
                    } finally {
                        agente.cerrar();
                    }
                }
                T.verdad(String.join("\n", lineas(dir.resolve("t.csv"))).contains("etapa_fallo"), "el fallo queda en el CSV");
            }
        });
    }
}
