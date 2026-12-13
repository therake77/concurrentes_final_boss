package vigia;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import vigia.nucleo.CanalArchivos;
import vigia.nucleo.CargadorFrames;
import vigia.nucleo.Claves;
import vigia.nucleo.ClienteAlta;
import vigia.nucleo.ClienteRegistros;
import vigia.nucleo.Conexion;
import vigia.nucleo.Direccion;
import vigia.nucleo.Entradas;
import vigia.nucleo.ErrorRemoto;
import vigia.nucleo.Escritor;
import vigia.nucleo.Hashes;
import vigia.nucleo.Lector;
import vigia.nucleo.Mensajes;
import vigia.nucleo.ModeloVigilante;
import vigia.nucleo.Plazos;
import vigia.nucleo.SesionVigilante;
import vigia.nucleo.Tipos;
import vigia.nucleo.Trama;

/**
 * El núcleo del cliente contra el {@code MainServer} real: 4 procesos en 127.0.0.1 con puertos libres, configuración y
 * datos en la carpeta de trabajo. {@code ./build.sh integracion [vr|tendermint]}.
 *
 * <p>Argumentos: carpeta con las clases de {@code mainserver-java}, carpeta de trabajo y algoritmos.
 */
public final class IntegracionMainServer {
    private IntegracionMainServer() {}

    private static final int N = 4;

    public static void main(String[] args) throws Exception {
        Path clases = Paths.get(args[0]);
        Path trabajo = Paths.get(args[1]);
        List<String> algoritmos = args.length > 2 ? Arrays.asList(args).subList(2, args.length)
                : Arrays.asList("vr", "tendermint");
        System.out.println("== las entradas del servidor de desarrollo en la máquina de estados real");
        T.caso("MaquinaEstados acepta lo que emite el servidor de desarrollo", () -> contraMaquinaReal(clases));
        for (String algoritmo : algoritmos) {
            try (Cluster c = new Cluster(clases, trabajo, algoritmo)) {
                System.out.println("== MainServer " + algoritmo + " en " + c.carpeta);
                escenario(c);
            }
        }
        System.out.println(T.fallos == 0 ? "OK: " + T.casos + " casos" : "FALLAN " + T.fallos + " de " + T.casos);
        System.exit(T.fallos == 0 ? 0 : 1);
    }

    /** Aplica a {@code mainserver.node.MaquinaEstados} (por reflexión) el log que arma el servidor de desarrollo. */
    private static void contraMaquinaReal(Path clases) throws Exception {
        try (URLClassLoader cargador = new URLClassLoader(new URL[] {clases.toUri().toURL()});
                ServidorDesarrollo s = new ServidorDesarrollo(1, 0)) {
            s.camara(1, "Puerta");
            s.persona("Ana");
            s.persona("Beto");
            s.manual("hola");
            s.detectar(1, 1000, new Entradas.Caja(10, 10, 50, 60, 2, 0.7f), new Entradas.Caja(90, 10, 50, 60, 0, -0.2f));
            s.quitarCamara(1);
            Class<?> k = cargador.loadClass("mainserver.node.MaquinaEstados");
            Object maquina = k.getConstructor(int.class).newInstance(4);
            java.lang.reflect.Method aplicar = k.getMethod("apply", long.class, byte[].class);
            long indice = 0;
            List<byte[]> log = new ArrayList<>();
            log.add(T.deHex(EjemplosContrato.KIT[3])); // embeddings versión 1
            for (long i = 1; i <= s.ultimo(); i++) log.add(s.entrada(i));
            for (byte[] entrada : log) {
                Object r = aplicar.invoke(maquina, ++indice, entrada);
                java.lang.reflect.Method resultado = r.getClass().getMethod("result");
                resultado.setAccessible(true);
                T.igual(0, resultado.invoke(r), "resultado de la entrada " + indice);
            }
        }
    }

    // ------------------------------------------------------------------ clúster

    private static final class Cluster implements AutoCloseable {
        final Path clases;
        final Path carpeta;
        final String algoritmo;
        final String corrida;
        final Path configuracion;
        final List<Direccion> direcciones = new ArrayList<>();
        final Process[] procesos = new Process[N + 1];
        private final Thread gancho;

        Cluster(Path clases, Path trabajo, String algoritmo) throws Exception {
            this.clases = clases;
            this.algoritmo = algoritmo;
            this.corrida = "it" + System.currentTimeMillis() % 1_000_000;
            this.carpeta = Files.createTempDirectory(trabajo, algoritmo + "-");
            StringBuilder p = new StringBuilder();
            List<ServerSocket> reservas = new ArrayList<>();
            for (int i = 1; i <= N; i++) {
                int[] puertos = new int[3];
                for (int j = 0; j < 3; j++) {
                    ServerSocket s = new ServerSocket(0);
                    reservas.add(s);
                    puertos[j] = s.getLocalPort();
                }
                p.append("node.").append(i).append("=127.0.0.1:").append(puertos[0]).append(':').append(puertos[1])
                        .append(':').append(puertos[2]).append('\n');
                direcciones.add(new Direccion(i, "127.0.0.1", puertos[0], puertos[2]));
            }
            for (ServerSocket s : reservas) s.close();
            p.append("vr.heartbeat=50\nvr.viewchange.timeout=400\n");
            p.append("tendermint.timeout.propose=300\ntendermint.timeout.propose.delta=100\n");
            p.append("tendermint.timeout.prevote=150\ntendermint.timeout.prevote.delta=50\n");
            p.append("tendermint.timeout.precommit=150\ntendermint.timeout.precommit.delta=50\n");
            p.append("tendermint.catchup.interval=150\n");
            this.configuracion = carpeta.resolve("cluster.properties");
            Files.write(configuracion, p.toString().getBytes(StandardCharsets.UTF_8));
            this.gancho = new Thread(this::matarTodos);
            Runtime.getRuntime().addShutdownHook(gancho);
            for (int i = 1; i <= N; i++) lanzar(i);
            T.esperar("los 4 nodos activos", 20000, () -> activos() == N);
        }

        void lanzar(int id) throws IOException {
            ProcessBuilder b = new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin"
                    + File.separator + "java", "-Xmx256m", "-cp", clases.toString(), "mainserver.node.Main",
                    "--config", configuracion.toString(), "--id", String.valueOf(id), "--algorithm", algoritmo,
                    "--run", corrida, "--data", carpeta.resolve("datos").toString());
            b.redirectErrorStream(true);
            b.redirectOutput(ProcessBuilder.Redirect.appendTo(carpeta.resolve("nodo-" + id + ".txt").toFile()));
            procesos[id] = b.start();
        }

        void matar(int id) throws InterruptedException {
            procesos[id].destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }

        void senal(int id, String senal) throws Exception {
            int r = new ProcessBuilder("kill", "-" + senal, String.valueOf(procesos[id].pid())).inheritIO().start()
                    .waitFor();
            T.igual(0, r, "kill -" + senal);
        }

        void matarTodos() {
            for (Process p : procesos) if (p != null) p.destroyForcibly();
        }

        private int activos() {
            int n = 0;
            for (Direccion d : direcciones) if (estaActivo(d)) n++;
            return n;
        }

        private boolean estaActivo(Direccion d) {
            try (Conexion c = Conexion.abrir(d.host, d.puertoClientes, 300, 1000)) {
                c.enviar(Tipos.STATE_REQ, new byte[0]);
                Trama t = c.leer();
                Lector l = new Lector(t.carga);
                l.u8();
                l.str();
                l.u8();
                l.str();
                return l.u8() == 1;
            } catch (IOException e) {
                return false;
            }
        }

        /** Índice confirmado que anuncia una instancia, o -1. */
        long confirmado(int id) {
            Direccion d = direcciones.get(id - 1);
            try (Conexion c = Conexion.abrir(d.host, d.puertoClientes, 300, 1000)) {
                c.enviar(Tipos.CLIENT_HELLO, Mensajes.clientHello(1, "and-itest", Tipos.PAPEL_VIGILANTE));
                return Mensajes.clientWelcome(c.leer().carga).indice;
            } catch (IOException e) {
                return -1;
            }
        }

        long confirmado() {
            long m = -1;
            for (int i = 1; i <= N; i++) m = Math.max(m, confirmado(i));
            return m;
        }

        @Override
        public void close() throws Exception {
            matarTodos();
            for (Process p : procesos) if (p != null) p.waitFor(5, TimeUnit.SECONDS);
            Runtime.getRuntime().removeShutdownHook(gancho);
        }
    }

    // ------------------------------------------------------------------ escenario

    /** Lo que la sesión fue recibiendo, por índice. */
    private static final class Recibido implements SesionVigilante.Escucha {
        final T.Registro r = new T.Registro();
        final Map<Long, byte[]> entradas = new ConcurrentHashMap<>();

        @Override
        public void entrada(long indice, byte[] entrada) {
            r.entrada(indice, entrada);
            entradas.put(indice, entrada);
        }

        @Override
        public void estado(SesionVigilante.Estado e) {
            r.estado(e);
        }
    }

    private static Plazos plazos() {
        Plazos p = new Plazos();
        p.conexion = 800;
        p.respuesta = 4000;
        p.latido = 500;
        p.silencio = 2000;
        p.sondeo = 1500;
        p.esperaMinima = 100;
        p.esperaMaxima = 500;
        p.sinAvance = 30000;
        return p;
    }

    private static ClienteRegistros.Registro entrada(Claves claves, int tipo, byte[] cuerpo) {
        long seq = claves.siguiente();
        return new ClienteRegistros.Registro(seq, "tipo " + tipo,
                new Entradas.Sobre(tipo, claves.origen, seq, cuerpo).codificar());
    }

    private static byte[] camara(int id, String nombre) {
        return new Escritor().u16(id).str("http://127.0.0.1:9/video").str(nombre).aBytes();
    }

    private static byte[] sintetica() {
        return new Entradas.Deteccion(0, 0, System.currentTimeMillis(), 0, new byte[32],
                new Entradas.Caja[] {new Entradas.Caja(0, 0, 1, 1, 0, 0f)}).cuerpo();
    }

    private static List<ClienteRegistros.Registro> manuales(ClienteRegistros c, int n, String prefijo) {
        List<ClienteRegistros.Registro> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(c.preparar(prefijo + " " + i));
        return l;
    }

    private static final ClienteRegistros.Progreso NADA = r -> { };

    private static void enviar(ClienteRegistros c, List<ClienteRegistros.Registro> lote) {
        c.enviar(lote, NADA, () -> false);
        for (ClienteRegistros.Registro r : lote) {
            T.igual(ClienteRegistros.Situacion.CONFIRMADO, r.situacion, r.texto + " " + r.error);
        }
    }

    private static void escenario(Cluster k) {
        Claves claves = new Claves(Claves.nuevoIdCliente(), System.currentTimeMillis());
        ClienteRegistros registros = new ClienteRegistros(k.direcciones, claves, plazos());
        Recibido recibido = new Recibido();
        ModeloVigilante modelo = new ModeloVigilante();
        SesionVigilante sesion = new SesionVigilante(k.direcciones, claves.idCliente, modelo, plazos(), recibido);
        AtomicInteger confirmadosTotales = new AtomicInteger();
        try {
            T.caso("registros antes de conectar: cámara, 20 manuales y 3 detecciones sintéticas", () -> {
                List<ClienteRegistros.Registro> l = new ArrayList<>();
                l.add(entrada(claves, Entradas.CAMERA_ADD, camara(1, "Puerta")));
                l.addAll(manuales(registros, 20, "previo"));
                for (int i = 0; i < 3; i++) l.add(entrada(claves, Entradas.DETECTION, sintetica()));
                enviar(registros, l);
                confirmadosTotales.addAndGet(l.size());
            });

            T.caso("vigilante: catálogo, historial y suscripción", () -> {
                sesion.iniciar();
                T.esperar("conexión", 10000, () -> sesion.estado().conectado);
                T.esperar("al día", 5000, () -> modelo.ultimoIndice() == k.confirmado());
                T.igual("{1=Puerta}", modelo.camaras().toString(), "catálogo");
                T.igual(k.corrida, modelo.corrida(), "corrida");
                T.igual(1L, (long) recibido.r.indices.get(0), "historial desde el principio");
                recibido.r.contiguos();
                T.igual(3L, modelo.sinteticas(), "sintéticas ignoradas");
                T.igual(0, modelo.filas().size(), "sin filas");
                System.out.println("        conectado a la instancia " + sesion.estado().idNodo + " ("
                        + sesion.estado().algoritmo + "), índice " + modelo.ultimoIndice());
            });

            T.caso("un registro manual llega como EVENT con los mismos bytes", () -> {
                List<ClienteRegistros.Registro> uno = manuales(registros, 1, "en vivo");
                enviar(registros, uno);
                long i = uno.get(0).indice;
                T.esperar("evento", 5000, () -> recibido.entradas.containsKey(i));
                T.igual(uno.get(0).entrada, recibido.entradas.get(i), "bytes");
            });

            T.caso("matar la instancia conectada durante una ráfaga: ni se pierden ni se repiten índices", () -> {
                int caida = sesion.estado().idNodo;
                List<ClienteRegistros.Registro> lote = manuales(registros, 3000, "rafaga");
                Thread envio = new Thread(() -> registros.enviar(lote, NADA, () -> false));
                envio.start();
                T.esperar("la ráfaga empezó", 10000,
                        () -> lote.get(200).situacion == ClienteRegistros.Situacion.CONFIRMADO);
                k.matar(caida);
                envio.join(60000);
                T.cierto(!envio.isAlive(), "el envío no terminó");
                for (ClienteRegistros.Registro r : lote) {
                    T.igual(ClienteRegistros.Situacion.CONFIRMADO, r.situacion, r.texto);
                }
                T.esperar("el vigilante cambió", 10000,
                        () -> sesion.estado().conectado && sesion.estado().idNodo != caida);
                T.esperar("al día", 10000, () -> modelo.ultimoIndice() == k.confirmado());
                recibido.r.contiguos();
                // Cada registro aparece en el log una sola vez (los reenvíos quedan como lápidas).
                Map<Long, Integer> veces = new HashMap<>();
                for (byte[] e : recibido.entradas.values()) {
                    Entradas.Sobre s = Entradas.sobre(e);
                    if (s.tipo != Entradas.LAPIDA && s.origen.equals(claves.origen)) veces.merge(s.seq, 1, Integer::sum);
                }
                for (ClienteRegistros.Registro r : lote) {
                    T.igual(1, veces.get(r.seq), "apariciones de " + r.texto);
                    T.igual(r.entrada, recibido.entradas.get(r.indice), "índice de " + r.texto);
                }
                System.out.println("        maté la instancia " + caida + "; sigue en la " + sesion.estado().idNodo
                        + ", índice " + modelo.ultimoIndice() + ", " + recibido.r.indices.size() + " índices seguidos");
                k.lanzar(caida);
                T.esperar("relanzada", 20000, () -> k.confirmado(caida) >= 0);
            });

            T.caso("instancia congelada (SIGSTOP, el socket no se cierra): cambia por silencio", () -> {
                if (System.getProperty("os.name").startsWith("Windows")) {
                    System.out.println("        sin SIGSTOP en Windows: no se prueba");
                    return;
                }
                T.esperar("conectado", 10000, () -> sesion.estado().conectado);
                int congelada = sesion.estado().idNodo;
                k.senal(congelada, "STOP");
                try {
                    long antes = System.nanoTime();
                    T.esperar("cambio", 10000,
                            () -> sesion.estado().conectado && sesion.estado().idNodo != congelada);
                    long ms = (System.nanoTime() - antes) / 1_000_000;
                    enviar(registros, manuales(registros, 50, "con una congelada"));
                    T.esperar("al día", 10000, () -> modelo.ultimoIndice() == k.confirmado());
                    recibido.r.contiguos();
                    System.out.println("        congelé la instancia " + congelada + "; a los " + ms
                            + " ms seguía con la " + sesion.estado().idNodo + ", índice " + modelo.ultimoIndice());
                } finally {
                    k.senal(congelada, "CONT");
                }
            });

            T.caso("alta y baja de cámaras en vivo actualizan los nombres", () -> {
                List<ClienteRegistros.Registro> l = new ArrayList<>();
                l.add(entrada(claves, Entradas.CAMERA_ADD, camara(2, "Patio")));
                l.add(entrada(claves, Entradas.CAMERA_REMOVE, new Escritor().u16(1).aBytes()));
                enviar(registros, l);
                T.esperar("cámaras", 5000, () -> modelo.camaras().toString().equals("{2=Patio}"));
            });

            T.caso("lo que los clientes no pueden enviar se rechaza", () -> {
                List<ClienteRegistros.Registro> l = new ArrayList<>();
                l.add(entrada(claves, Entradas.PERSON_ADD, new Escritor().str("x").aBytes()));
                l.add(entrada(claves, Entradas.CAMERA_ADD, camara(2, "repetida")));
                registros.enviar(l, NADA, () -> false);
                T.igual(ClienteRegistros.Situacion.RECHAZADO, l.get(0).situacion, "PERSON_ADD (ERROR 12)");
                T.cierto(l.get(0).error.contains("no pueden"), l.get(0).error);
                T.igual(ClienteRegistros.Situacion.RECHAZADO, l.get(1).situacion, "cámara repetida (ERROR 32)");
                T.cierto(l.get(1).error.contains("Ya existe"), l.get(1).error);
            });

            byte[] foto = ServidorDesarrollo.frame(1, 1, new Entradas.Caja(200, 100, 150, 180, 1, 1f));
            T.caso("FILE_PUT por una instancia y FILE_GET por las demás", () -> {
                byte[] id = Hashes.sha256(foto);
                try (CanalArchivos c = new CanalArchivos(k.direcciones, plazos())) {
                    int copias = c.subir(id, foto);
                    T.cierto(copias >= 3, "copias " + copias);
                }
                for (int i = 0; i < N; i++) {
                    try (CanalArchivos c = new CanalArchivos(Arrays.asList(k.direcciones.get(i)), plazos())) {
                        T.igual(foto, c.bajar(id), "desde la instancia " + (i + 1));
                    }
                }
                try (CargadorFrames f = new CargadorFrames(k.direcciones, plazos(), 2, 1_000_000, 10)) {
                    AtomicInteger n = new AtomicInteger();
                    f.pedir(id, (d, e) -> n.set(d == null ? -1 : d.length));
                    T.esperar("cargador", 5000, () -> n.get() != 0);
                    T.igual(foto.length, n.get(), "tamaño");
                }
                try (CanalArchivos c = new CanalArchivos(k.direcciones, plazos())) {
                    c.bajar(Hashes.sha256(new byte[] {1, 2, 3}));
                    throw new AssertionError("encontró un blob inexistente");
                } catch (ErrorRemoto e) {
                    T.igual(ErrorRemoto.BLOB_NO_ENCONTRADO, e.codigo, "código");
                }
                System.out.println("        blob de " + foto.length + " B leído igual desde las 4 instancias");
            });

            T.caso("ENROLL: MainServer responde ERROR 23 y el cliente lo explica", () -> {
                ClienteAlta a = new ClienteAlta(k.direcciones, claves, plazos());
                try {
                    a.enviar(a.preparar("Ana", PruebasEscritura.fotos(3)), p -> { });
                    throw new AssertionError("el alta no falló: ¿ya está implementada? revisar esta prueba");
                } catch (ErrorRemoto e) {
                    T.igual(ErrorRemoto.SIN_IA, e.codigo, "código");
                    System.out.println("        " + e.getMessage());
                }
            });

            T.caso("un vigilante nuevo toma solo los últimos 500 índices", () -> {
                ModeloVigilante m = new ModeloVigilante();
                Recibido r = new Recibido();
                try (SesionVigilante s = new SesionVigilante(k.direcciones, claves.idCliente, m, plazos(), r)) {
                    s.iniciar();
                    T.esperar("conexión", 10000, () -> s.estado().conectado);
                    T.esperar("al día", 5000, () -> m.ultimoIndice() == k.confirmado());
                    T.igual(m.ultimoIndice() - 499, (long) r.r.indices.get(0), "primer índice");
                    r.r.contiguos();
                    T.igual("{2=Patio}", m.camaras().toString(), "catálogo");
                }
            });

            T.caso("brecha de más de 10 000: ERROR 13 y recuperación por HISTORY_REQ", () -> {
                sesion.close();
                long antes = modelo.ultimoIndice();
                enviar(registros, manuales(registros, 10_500, "brecha"));
                T.cierto(k.confirmado() - antes > 10_000, "la brecha no bastó");
                Recibido r = new Recibido();
                try (SesionVigilante s = new SesionVigilante(k.direcciones, claves.idCliente, modelo, plazos(), r)) {
                    s.iniciar();
                    T.esperar("conexión", 30000, () -> s.estado().conectado);
                    T.esperar("al día", 10000, () -> modelo.ultimoIndice() == k.confirmado());
                    T.igual(antes + 1, (long) r.r.indices.get(0), "reanuda en el siguiente");
                    r.r.contiguos();
                    T.cierto(r.r.estados.stream().anyMatch(e -> e.startsWith("poniéndose al día")),
                            "no pasó por ERROR 13: " + r.r.estados);
                    System.out.println("        " + r.r.indices.size() + " índices recuperados desde el " + antes);
                }
            });
        } finally {
            sesion.close();
        }
    }
}
