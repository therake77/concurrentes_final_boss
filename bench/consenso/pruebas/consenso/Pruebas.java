package consenso;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Pruebas sin JUnit. Sale con código 1 si alguna falla. */
public final class Pruebas {
    private Pruebas() {}

    private static int bien;
    private static int mal;

    private interface Cuerpo {
        void correr() throws Exception;
    }

    private static void prueba(String nombre, Cuerpo c) {
        try {
            c.correr();
            bien++;
            System.out.println("  ok    " + nombre);
        } catch (Throwable t) {
            mal++;
            System.out.println("  FALLA " + nombre + ": " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void exigir(boolean c, String m) {
        if (!c) throw new AssertionError(m);
    }

    private static void igual(Object esperado, Object actual) {
        if (!esperado.equals(actual)) throw new AssertionError("esperado <" + esperado + "> y fue <" + actual + ">");
    }

    private static void igualBytes(String esperadoHex, byte[] actual) {
        byte[] e = Cable.deHex(esperadoHex);
        exigir(Arrays.equals(e, actual), "bytes distintos:\n  esperado " + Cable.hex(e) + "\n  actual   " + Cable.hex(actual));
    }

    private static void cerca(double esperado, double actual, double tol, String que) {
        exigir(Math.abs(esperado - actual) <= tol, que + ": esperado " + esperado + " ± " + tol + " y fue " + actual);
    }

    // ================================================================ ejemplos copiados verbatim de los documentos

    /** interfaces.md §2.7: CLIENT_HELLO (reqId 1, and-1a2b3c4d, vigilante). */
    private static final String HEX_HELLO =
            "00 00 00 18 10 00 00 00 00 00 00 00 01 00 0c 61 6e 64 2d 31 61 32 62 33 63 34 64 01";
    /** interfaces.md §2.7: CLIENT_WELCOME (reqId 1, nodo 2, líder 1, índice 42, instancias 1 y 2). */
    private static final String HEX_WELCOME =
            "00 00 00 3d 11 00 00 00 00 00 00 00 01 02 01 00 00 00 00 00 00 00 2a 00 02 01 00 0d 31 39 32 2e 31 36 38 2e 35 30 2e 31 31 1b 59 1c 21 02 00 0d 31 39 32 2e 31 36 38 2e 35 30 2e 31 32 1b 5a 1c 22";
    /** interfaces.md §1.2: ERROR 20 con reqId 3. */
    private static final String HEX_ERROR_20 =
            "00 00 00 26 01 00 14 00 00 00 00 00 00 00 03 00 19 6c 61 20 66 6f 74 6f 20 32 20 6e 6f 20 74 69 65 6e 65 20 72 6f 73 74 72 6f";
    /** maquina-estados.md §7, entrada 24: DETECTION sintética (origen bench-1-1733600000000, seq 1). */
    private static final String HEX_KIT_24 = "01 00 15 62 65 6e 63 68 2d 31 2d 31 37 33 33 36 30 30 30 30 30 30 30 30 "
            + "00 00 00 00 00 00 00 01 00 00 00 00 00 01 93 a2 9e 4e 40 00 00 00 00 00 00 00 20 "
            + "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 "
            + "00 01 00 00 00 00 00 01 00 01 00 00 00 00 00 00 00 00";
    /** Campos de la entrada 24: horaMs 0x0000_0193_a29e_4e40. */
    private static final long KIT_24_HORA_MS = 0x0193a29e4e40L;

    private static byte[] enCable(Cable.Trama t) {
        return t.enCable();
    }

    private static Cable.Trama leerTrama(String hex) throws IOException {
        return Cable.leer(new DataInputStream(new ByteArrayInputStream(Cable.deHex(hex))));
    }

    // ================================================================ nodo falso para probar el generador

    /** Instancia simulada del puerto de clientes: SUBMIT_OK con índice creciente, idempotente por origen y seq. */
    private static final class NodoFalso implements AutoCloseable {
        final int id;
        final ServerSocket server;
        final Map<String, Long> dedup;
        final AtomicLong indice;
        final List<Socket> conexiones = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger recibidos = new AtomicInteger();
        final AtomicInteger respondidos = new AtomicInteger();
        volatile NodoFalso redirigirA;
        final AtomicInteger errores5 = new AtomicInteger();
        volatile int retardoMs;
        volatile int mudoTras = Integer.MAX_VALUE;
        volatile int erroresDesde;
        volatile int morirTras = Integer.MAX_VALUE;
        volatile Runnable alMorir = () -> {};
        volatile Cable.Estado estado;
        volatile boolean muerto;

        NodoFalso(int id, Map<String, Long> dedup, AtomicLong indice) throws IOException {
            this.id = id;
            this.dedup = dedup;
            this.indice = indice;
            this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(this::aceptar, "falso-accept-" + id);
            t.setDaemon(true);
            t.start();
        }

        Nodo nodo() {
            return new Nodo(id, "127.0.0.1", server.getLocalPort(), 0, 0);
        }

        private void aceptar() {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    conexiones.add(s);
                    Thread t = new Thread(() -> atender(s), "falso-conn-" + id);
                    t.setDaemon(true);
                    t.start();
                } catch (IOException e) {
                    return;
                }
            }
        }

        private void escribir(Socket s, Cable.Trama t) throws IOException {
            synchronized (s) {
                s.getOutputStream().write(enCable(t));
                s.getOutputStream().flush();
            }
        }

        private void atender(Socket s) {
            try {
                DataInputStream in = new DataInputStream(s.getInputStream());
                while (true) {
                    Cable.Trama t = Cable.leer(in);
                    switch (t.tipo()) {
                        case Cable.CLIENT_HELLO: {
                            Cable.Lector l = new Cable.Lector(t.carga());
                            long req = l.u64();
                            escribir(s, Cable.clientWelcome(req, id, 0, indice.get(), List.of()));
                            break;
                        }
                        case Cable.STATE_REQ: {
                            Cable.Estado e = estado;
                            if (e != null) escribir(s, Cable.stateResp(e));
                            break;
                        }
                        case Cable.SUBMIT:
                            submit(s, t.carga());
                            break;
                        default:
                            break;
                    }
                }
            } catch (IOException | InterruptedException e) {
                // cerrada
            }
        }

        private void submit(Socket s, byte[] carga) throws IOException, InterruptedException {
            Cable.Lector l = new Cable.Lector(carga);
            long req = l.u64();
            byte[] entrada = l.bytes();
            int n = recibidos.incrementAndGet();
            if (n > mudoTras) return;
            NodoFalso r = redirigirA;
            if (r != null) {
                escribir(s, Cable.redirect(r.id, "127.0.0.1", r.server.getLocalPort()));
                return;
            }
            if (n > erroresDesde && errores5.getAndUpdate(x -> x > 0 ? x - 1 : 0) > 0) {
                escribir(s, Cable.error(5, req, "sin quórum"));
                return;
            }
            if (retardoMs > 0) Thread.sleep(retardoMs);
            Cable.Lector e = new Cable.Lector(entrada);
            e.u8();
            String clave = e.str() + "#" + e.u64();
            long idx = dedup.computeIfAbsent(clave, k -> indice.incrementAndGet());
            escribir(s, Cable.submitOk(req, idx));
            if (respondidos.incrementAndGet() == morirTras) {
                morir();
                alMorir.run();
            }
        }

        void morir() {
            muerto = true;
            close();
        }

        @Override
        public void close() {
            try {
                server.close();
            } catch (IOException e) {
                // ya cerrado
            }
            synchronized (conexiones) {
                for (Socket s : conexiones) {
                    try {
                        s.close();
                    } catch (IOException e) {
                        // ya cerrado
                    }
                }
            }
        }
    }

    private static NodoFalso falso(int id) throws IOException {
        return new NodoFalso(id, new ConcurrentHashMap<>(), new AtomicLong());
    }

    private static Generador.Parametros par(List<Nodo> nodos, int conexiones, int ventana, long total, long corteMs) {
        return new Generador.Parametros(nodos, conexiones, ventana, total, corteMs * 1_000_000L, 1, 5000, 0);
    }

    private static Cable.Estado estado(int id, long confirmado, String hash, long enviadas) {
        byte[] h = new byte[32];
        byte[] src = hash.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(src, 0, h, 0, Math.min(src.length, 32));
        Map<Integer, long[]> c = new LinkedHashMap<>();
        c.put(0x50, new long[] {enviadas, enviadas / 2});
        return new Cable.Estado(id, "java", 2, "t", 1, id == 1 ? 2 : 0, 1, 0, 1, confirmado, confirmado, h, c);
    }

    // ================================================================ pruebas

    public static void main(String[] args) throws Exception {
        System.out.println("Cable (ejemplos de interfaces.md y maquina-estados.md, copiados tal cual)");
        prueba("CLIENT_HELLO papel 1 da los bytes de interfaces.md §2.7", () ->
                igualBytes(HEX_HELLO, enCable(Cable.clientHello(1, "and-1a2b3c4d", 1))));
        prueba("CLIENT_HELLO papel 5 (banco de pruebas) solo cambia el último byte", () -> {
            byte[] h5 = enCable(Cable.clientHello(7, "bench-0a1b2c3d", Cable.PAPEL_BANCO));
            byte[] h1 = enCable(Cable.clientHello(7, "bench-0a1b2c3d", 1));
            igual(h1.length, h5.length);
            igual(5, h5[h5.length - 1] & 0xFF);
            for (int i = 0; i < h5.length - 1; i++) igual(h1[i], h5[i]);
            igualBytes("00 00 00 1a 10 00 00 00 00 00 00 00 07 00 0e 62 65 6e 63 68 2d 30 61 31 62 32 63 33 64 05", h5);
        });
        prueba("CLIENT_WELCOME de interfaces.md §2.7 se decodifica", () -> {
            Cable.Trama t = leerTrama(HEX_WELCOME);
            igual(Cable.CLIENT_WELCOME, t.tipo());
            Cable.Bienvenida b = Cable.leerBienvenida(t.carga());
            igual(1L, b.reqId());
            igual(2, b.idNodo());
            igual(1, b.idLider());
            igual(42L, b.indiceConfirmado());
            igual(2, b.instancias().size());
            igual("192.168.50.11", b.instancias().get(0).host());
            igual(0x1b59, b.instancias().get(0).puertoClientes());
            igual(0x1c21, b.instancias().get(0).puertoArchivos());
            igual("192.168.50.12", b.instancias().get(1).host());
            igual(0x1b5a, b.instancias().get(1).puertoClientes());
            igualBytes(HEX_WELCOME, enCable(Cable.clientWelcome(1, 2, 1, 42, b.instancias())));
        });
        prueba("ERROR 20 de interfaces.md §1.2 se decodifica", () -> {
            Cable.Trama t = leerTrama(HEX_ERROR_20);
            Cable.Fallo f = Cable.leerError(t.carga());
            igual(20, f.codigo());
            igual(3L, f.reqId());
            igual("la foto 2 no tiene rostro", f.mensaje());
            igualBytes(HEX_ERROR_20, enCable(Cable.error(20, 3, "la foto 2 no tiene rostro")));
        });
        prueba("SUBMIT lleva reqId y la entrada como bytes (la entrada 24 del kit)", () -> {
            // interfaces.md §2.7 no trae un ejemplo de SUBMIT: se arma con la regla de la tabla (u64 reqId, bytes entrada).
            byte[] kit = Cable.deHex(HEX_KIT_24);
            igual(101, kit.length);
            byte[] s = enCable(Cable.submit(1, kit));
            igualBytes("00 00 00 72 13 00 00 00 00 00 00 00 01 00 00 00 65 " + HEX_KIT_24, s);
        });
        prueba("la DETECTION sintética con los campos de la entrada 24 da los bytes del kit", () -> {
            byte[] e = Cable.detectionSintetica("bench-1-1733600000000", 1, KIT_24_HORA_MS, 1);
            igualBytes(HEX_KIT_24, e);
        });
        prueba("tamaño de la entrada: 1 + 2 + |origen| + 8 + 53 + 16 × cajas", () -> {
            String o = "bench-0a1b2c3d-1733600000000";
            for (int k : new int[] {1, 2, 32}) {
                igual(1 + 2 + o.length() + 8 + 53 + 16 * k, Cable.detectionSintetica(o, 5, 1, k).length);
            }
            // el tamaño no depende de seq ni de la hora
            igual(Cable.detectionSintetica(o, 1, 1, 1).length, Cable.detectionSintetica(o, 999_999_999L, 5, 1).length);
        });
        prueba("la entrada sintética es válida para el nodo: idInstancia 0, cámara 0, personaId 0", () -> {
            byte[] e = Cable.detectionSintetica("bench-aabbccdd-1", 3, 10, 2);
            Cable.Lector l = new Cable.Lector(e);
            igual(1, l.u8());
            igual("bench-aabbccdd-1", l.str());
            igual(3L, l.u64());
            igual(0, l.u8()); // idInstancia
            igual(0, l.u16()); // cámara
            igual(10L, l.u64());
            igual(0L, l.u32());
            igual(32, l.bytes().length);
            igual(2, l.u16());
            for (int i = 0; i < 2; i++) {
                l.u16();
                l.u16();
                exigir(l.u16() > 0 && l.u16() > 0, "ancho y alto > 0");
                igual(0L, l.u32()); // personaId
                l.u32();
            }
            l.fin();
        });
        prueba("STATE_RESP: ida y vuelta con contadores", () -> {
            Cable.Estado e = estado(3, 77, "abc", 1000);
            Cable.Estado d = Cable.leerEstado(Cable.stateResp(e).carga());
            igual(3, d.idNodo());
            igual(77L, d.confirmado());
            igual(32, d.hash().length);
            igual(1000L, d.enviadas());
            igual(500L, d.recibidas());
            igual(1, d.contadores().size());
        });
        prueba("una carga con bytes sobrantes o truncada es Malformada", () -> {
            byte[] ok = Cable.error(5, 1, "x").carga();
            byte[] mas = Arrays.copyOf(ok, ok.length + 1);
            boolean lanzo = false;
            try {
                Cable.leerError(mas);
            } catch (Cable.Malformada e) {
                lanzo = true;
            }
            exigir(lanzo, "debía lanzar Malformada por el byte sobrante");
            lanzo = false;
            try {
                Cable.leerError(Arrays.copyOf(ok, ok.length - 1));
            } catch (Cable.Malformada e) {
                lanzo = true;
            }
            exigir(lanzo, "debía lanzar Malformada por la carga truncada");
        });
        prueba("un largo de trama 0 o mayor que 1 MiB + 1 cierra", () -> {
            for (String h : new String[] {"00 00 00 00 01", "00 10 00 02 01"}) {
                boolean lanzo = false;
                try {
                    leerTrama(h);
                } catch (IOException e) {
                    lanzo = true;
                }
                exigir(lanzo, "debía rechazar " + h);
            }
        });
        prueba("hex: ida y vuelta y rechazo de basura", () -> {
            igual("00ff10", Cable.hex(Cable.deHex("00 ff 10")));
            boolean lanzo = false;
            try {
                Cable.deHex("0g");
            } catch (IllegalArgumentException e) {
                lanzo = true;
            }
            exigir(lanzo, "0g no es hexadecimal");
        });

        System.out.println("Estadísticas");
        prueba("percentil por rango más cercano", () -> {
            long[] v = {1, 2, 3, 4};
            igual(2.0, Estadisticas.percentilOrdenado(v, 4, 50)); // ceil(0.5 × 4) = 2.º
            igual(4.0, Estadisticas.percentilOrdenado(v, 4, 99)); // ceil(3.96) = 4.º
            igual(1.0, Estadisticas.percentilOrdenado(v, 4, 1));
            igual(4.0, Estadisticas.percentilOrdenado(v, 4, 100));
            long[] c = new long[100];
            for (int i = 0; i < 100; i++) c[i] = i + 1;
            igual(50.0, Estadisticas.percentilOrdenado(c, 100, 50));
            igual(99.0, Estadisticas.percentilOrdenado(c, 100, 99));
            igual(7.0, Estadisticas.percentilOrdenado(new long[] {7}, 1, 99));
            exigir(Double.isNaN(Estadisticas.percentilOrdenado(new long[0], 0, 50)), "sin datos, NaN");
        });
        prueba("percentil ordena una copia y no toca el original", () -> {
            long[] v = {9, 1, 5, 3, 7};
            igual(5.0, Estadisticas.percentil(v, 5, 50));
            igual(9L, v[0]);
        });
        prueba("percentil rechaza p fuera de (0, 100]", () -> {
            for (double p : new double[] {0, -1, 100.1}) {
                boolean lanzo = false;
                try {
                    Estadisticas.percentilOrdenado(new long[] {1, 2}, 2, p);
                } catch (IllegalArgumentException e) {
                    lanzo = true;
                }
                exigir(lanzo, "p = " + p);
            }
        });
        prueba("throughput y proyección de una carga cortada (D-20)", () -> {
            cerca(100.0, Estadisticas.throughput(1000, 10.0), 1e-9, "throughput");
            // 1 000 000 de carga, 50 000 confirmadas en 600 s: 83,33 /s; la carga completa tardaría 12 000 s
            cerca(50000 / 600.0, Estadisticas.throughput(50000, 600), 1e-9, "throughput parcial");
            cerca(12000.0, Estadisticas.proyeccionSegundos(1_000_000, 50000, 600), 1e-6, "proyección");
            exigir(Double.isNaN(Estadisticas.proyeccionSegundos(1000, 0, 5)), "sin confirmadas no hay proyección");
            exigir(Double.isNaN(Estadisticas.throughput(5, 0)), "sin tiempo no hay throughput");
        });
        prueba("formato de números y duraciones", () -> {
            igual("3.14", Estadisticas.num(3.14159, 2));
            igual("n/d", Estadisticas.num(Double.NaN, 2));
            igual("12.5 s", Estadisticas.duracion(12.5));
            igual("12000.0 s (3 h 20 min 0 s)", Estadisticas.duracion(12000));
        });

        System.out.println("Configuración de nodos");
        prueba("lista host:puerto con ids por posición", () -> {
            List<Nodo> v = Nodo.deLista("10.0.0.1:7001, 10.0.0.2:7002");
            igual(2, v.size());
            igual(2, v.get(1).id());
            igual(7002, v.get(1).puertoClientes());
        });
        prueba("archivo de configuración node.<id>=host:clientes:consenso:archivos", () -> {
            Path f = Files.createTempFile("cluster", ".properties");
            try {
                Files.writeString(f, "node.2=h2:7002:7102:7202\nnode.1=h1:7001:7101:7201\nclient.request.timeout=3000\n");
                List<Nodo> v = Nodo.deArchivo(f);
                igual(2, v.size());
                igual(1, v.get(0).id());
                igual("h2", v.get(1).host());
                igual(7102, v.get(1).puertoConsenso());
            } finally {
                Files.deleteIfExists(f);
            }
        });
        prueba("cargas y pids de la línea de comandos", () -> {
            igual(1000L, Principal.carga("1000"));
            igual(10000L, Principal.carga("10k"));
            igual(1_000_000L, Principal.carga("1m"));
            igual(3, Principal.pids("100,200,300").size());
            igual(200L, Principal.pids("100,200").get(2));
            igual(77L, Principal.pids("3:77").get(3));
        });

        System.out.println("Verificador");
        prueba("mismo índice y mismo hash: OK; hash distinto en el mismo índice: FALLA", () -> {
            List<Verificador.Estado> ok = new ArrayList<>();
            List<Verificador.Estado> mal2 = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                Nodo n = new Nodo(i, "h", i, 0, 0);
                ok.add(new Verificador.Estado(n, estado(i, 100, "igual", 10)));
                mal2.add(new Verificador.Estado(n, estado(i, 100, i == 3 ? "otro" : "igual", 10)));
            }
            igual(Verificador.Veredicto.OK, Verificador.evaluar(ok, 4).veredicto());
            Verificador.Resultado r = Verificador.evaluar(mal2, 4);
            igual(Verificador.Veredicto.FALLA, r.veredicto());
            exigir(!r.aprobado(), "FALLA no es aprobado");
            exigir(r.detalle().contains("índice 100"), "el detalle dice en qué índice: " + r.detalle());
        });
        prueba("índices distintos sin contradicción: SIN_CONVERGER; hashes distintos en índices distintos no son falla", () -> {
            List<Verificador.Estado> v = new ArrayList<>();
            v.add(new Verificador.Estado(new Nodo(1, "h", 1, 0, 0), estado(1, 100, "a", 1)));
            v.add(new Verificador.Estado(new Nodo(2, "h", 2, 0, 0), estado(2, 99, "b", 1)));
            igual(Verificador.Veredicto.SIN_CONVERGER, Verificador.evaluar(v, 2).veredicto());
        });
        prueba("una instancia caída a propósito: OK_PARCIAL", () -> {
            List<Verificador.Estado> v = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                v.add(new Verificador.Estado(new Nodo(i, "h", i, 0, 0), estado(i, 5, "x", 1)));
            }
            v.add(new Verificador.Estado(new Nodo(4, "h", 4, 0, 0), null));
            igual(Verificador.Veredicto.OK_PARCIAL, Verificador.evaluar(v, 3).veredicto());
            // si se esperaban las 4 y una no responde, no se puede dar por bueno
            igual(Verificador.Veredicto.SIN_CONVERGER, Verificador.evaluar(v, 4).veredicto());
        });
        prueba("consulta de STATE_REQ por socket a instancias simuladas y verificación completa", () -> {
            try (NodoFalso a = falso(1); NodoFalso b = falso(2); NodoFalso c = falso(3)) {
                a.estado = estado(1, 50, "h", 10);
                b.estado = estado(2, 50, "h", 10);
                c.estado = estado(3, 50, "h", 10);
                List<Nodo> ns = List.of(a.nodo(), b.nodo(), c.nodo());
                igual(Verificador.Veredicto.OK, Verificador.verificar(ns, 3, 2000).veredicto());
                c.estado = estado(3, 50, "distinto", 10);
                igual(Verificador.Veredicto.FALLA, Verificador.verificar(ns, 3, 2000).veredicto());
                c.morir();
                igual(Verificador.Veredicto.OK_PARCIAL, Verificador.verificar(ns, 2, 500).veredicto());
            }
        });
        prueba("mensajes por commit: tramas enviadas entre fotos ÷ avance del índice", () -> {
            List<Verificador.Estado> a = new ArrayList<>();
            List<Verificador.Estado> d = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                Nodo n = new Nodo(i, "h", i, 0, 0);
                a.add(new Verificador.Estado(n, estado(i, 10, "x", 100)));
                d.add(new Verificador.Estado(n, estado(i, 110, "x", 100 + 250)));
            }
            // 4 nodos × 250 tramas = 1000 tramas para 100 commits
            cerca(10.0, Principal.msgsPorCommit(a, d), 1e-9, "msgs por commit");
            // un contador que retrocede (reinicio) invalida la medida
            d.set(1, new Verificador.Estado(new Nodo(2, "h", 2, 0, 0), estado(2, 110, "x", 5)));
            exigir(Double.isNaN(Principal.msgsPorCommit(a, d)), "contador retrocedido");
            d.set(1, new Verificador.Estado(new Nodo(2, "h", 2, 0, 0), null));
            exigir(Double.isNaN(Principal.msgsPorCommit(a, d)), "nodo sin respuesta");
        });

        System.out.println("Línea de tiempo y recuperación");
        prueba("cubetas de 10 ms y tiempo hasta el primer commit tras un evento", () -> {
            // commits cada 1 ms hasta t = 100, silencio hasta t = 400, luego sigue
            List<Long> acks = new ArrayList<>();
            for (long ms = 0; ms <= 100; ms++) acks.add(ms * 1_000_000L);
            for (long ms = 400; ms <= 450; ms++) acks.add(ms * 1_000_000L);
            long[] a = acks.stream().mapToLong(Long::longValue).toArray();
            TreeMap<Long, Long> c = LineaTiempo.cubetas(1_000_000L, 0, a);
            igual(10L, c.get(1_000_000L)); // 0 a 9 ms
            igual(1L, c.get(1_000_100L)); // solo el commit de 100 ms
            igual(300L, LineaTiempo.recuperacionMs(c, 1_000_100L));
            igual(290L, LineaTiempo.silencioMaxMs(c));
            igual(-1L, LineaTiempo.recuperacionMs(c, 2_000_000L));
        });
        prueba("la línea de tiempo se guarda y se vuelve a leer igual", () -> {
            TreeMap<Long, Long> c = new TreeMap<>();
            c.put(1000L, 5L);
            c.put(1010L, 7L);
            Path f = Files.createTempFile("acks", ".csv");
            try {
                LineaTiempo.escribir(f, c);
                igual(c, LineaTiempo.leer(f));
            } finally {
                Files.deleteIfExists(f);
            }
        });
        prueba("el evento puede darse como epoch ms o como ISO-8601", () -> {
            igual(1733600104000L, LineaTiempo.instante("1733600104000"));
            igual(1733600104000L, LineaTiempo.instante("2024-12-07T19:35:04Z"));
        });

        System.out.println("Salida");
        prueba("el CSV tiene el encabezado una sola vez y una fila por corrida", () -> {
            Path dir = Files.createTempDirectory("salida");
            Path f = dir.resolve("sub").resolve("r.csv");
            try {
                Salida.Fila a = new Salida.Fila().set("algoritmo", "vr").set("red", "loopback").set("carga", "1000");
                Salida.agregar(f, a);
                Salida.agregar(f, a.set("algoritmo", "tendermint"));
                List<String> l = Files.readAllLines(f);
                igual(3, l.size());
                igual(Salida.encabezado(), l.get(0));
                igual(Salida.COLUMNAS.size(), Salida.partir(l.get(1)).size());
                igual("vr", Salida.partir(l.get(1)).get(0));
                igual("tendermint", Salida.partir(l.get(2)).get(0));
            } finally {
                Files.deleteIfExists(f);
                Files.deleteIfExists(f.getParent());
                Files.deleteIfExists(dir);
            }
        });
        prueba("las columnas de D-20 están y en orden; comillas si hay comas", () -> {
            igual("algoritmo", Salida.COLUMNAS.get(0));
            igual("red", Salida.COLUMNAS.get(1));
            exigir(Salida.COLUMNAS.indexOf("cortada") < Salida.COLUMNAS.indexOf("proyeccion_estimada_s"), "orden");
            igual("\"a,b\"", Salida.csv("a,b"));
            igual("\"di\"\"jo\"", Salida.csv("di\"jo"));
            boolean lanzo = false;
            try {
                new Salida.Fila().set("no_existe", "1");
            } catch (IllegalArgumentException e) {
                lanzo = true;
            }
            exigir(lanzo, "columna desconocida");
        });
        prueba("el resumen de una corrida cortada marca la proyección como estimada", () -> {
            Salida.Fila f = new Salida.Fila().set("algoritmo", "vr").set("cortada", "tiempo")
                    .set("proyeccion_estimada_s", "12000.0");
            String r = Salida.resumen(f);
            exigir(r.contains("ESTIMADA"), r);
            exigir(r.contains("no medida"), r);
            exigir(!Salida.resumen(f.set("cortada", "no")).contains("ESTIMADA"), "completa: sin proyección");
        });

        System.out.println("Líneas de código y recursos");
        prueba("contar líneas de código: sin blancos ni comentarios", () -> {
            String src = "package a;\n\n// comentario\n/** javadoc\n * más\n */\nclass A {\n  String s = \"// no es comentario\";\n"
                    + "  /* bloque */ int x = 1; // cola\n  /* abre\n  cierra */\n  char c = '\"';\n}\n";
            igual(6, LineasCodigo.contar(src)); // package, class, String, int, char y la llave final
        });
        prueba("razón respecto de VR", () -> {
            LineasCodigo.Cuenta vr = new LineasCodigo.Cuenta("vr", 1, 1000, 1200);
            cerca(1.5, LineasCodigo.razon(new LineasCodigo.Cuenta("t", 1, 1500, 1800), vr), 1e-9, "razón");
            exigir(Double.isNaN(LineasCodigo.razon(new LineasCodigo.Cuenta("n", 0, 0, 0), vr)), "sin código, NaN");
            exigir(LineasCodigo.csv(List.of(vr, new LineasCodigo.Cuenta("n", 0, 0, 0))).contains("n,0,0,0,n/d"), "csv");
        });
        prueba("memoria de procesos: tasklist con separadores de miles de cualquier idioma", () -> {
            long[] a = Recursos.lineaTasklist("\"java.exe\",\"1234\",\"Console\",\"1\",\"123,456 K\"");
            igual(1234L, a[0]);
            igual(123456L * 1024, a[1]);
            long[] b = Recursos.lineaTasklist("\"java.exe\",\"77\",\"Console\",\"1\",\"98.765 K\"");
            igual(98765L * 1024, b[1]);
            exigir(Recursos.lineaTasklist("basura") == null, "basura");
            igual(2048L * 1024, Recursos.kbABytes("  2048 kB"));
        });
        prueba("CPU y RAM del propio proceso se pueden leer", () -> {
            Map<Integer, Long> m = new LinkedHashMap<>();
            m.put(1, ProcessHandle.current().pid());
            Recursos r = new Recursos(m, 50);
            r.iniciar();
            long fin = System.nanoTime() + 300_000_000L;
            double x = 0;
            while (System.nanoTime() < fin) x += Math.sqrt(x + 1);
            r.detener();
            exigir(x > 0, "evita que se elimine el lazo");
            exigir(r.procesosMedidos() == 1, "debía medir 1 proceso");
            exigir(r.cpuPct() > 10, "CPU = " + r.cpuPct());
            exigir(r.ramMb() > 5, "RAM = " + r.ramMb());
        });

        System.out.println("Generador de carga contra instancias simuladas");
        prueba("carga completa: todo confirmado, sin duplicados en el log y estadísticas coherentes", () -> {
            try (NodoFalso a = falso(1)) {
                Generador g = new Generador(par(List.of(a.nodo()), 4, 16, 2000, 60_000));
                Generador.Resultado r = g.ejecutar();
                igual(2000L, r.confirmadas());
                igual(Generador.Corte.NO, r.corte());
                igual(0L, r.rechazadas());
                igual(2000 + 4, a.dedup.size()); // 2000 transacciones + un sondeo por conexión
                igual(2000, r.latenciasNs().length);
                exigir(r.percentilMs(50) <= r.percentilMs(99), "p50 <= p99");
                exigir(r.percentilMs(50) > 0, "latencia positiva");
                exigir(r.throughput() > 0, "throughput positivo");
                exigir(Double.isNaN(r.proyeccionSegundos()), "sin corte no hay proyección");
                exigir(r.acksNs().length == 2000, "una marca de tiempo por commit");
            }
        });
        prueba("sigue REDIRECT: las conexiones se mueven al nodo que acepta", () -> {
            try (NodoFalso b = falso(2); NodoFalso a = falso(1)) {
                a.redirigirA = b;
                Generador g = new Generador(par(List.of(a.nodo(), b.nodo()), 3, 8, 600, 60_000));
                Generador.Resultado r = g.ejecutar();
                igual(600L, r.confirmadas());
                igual(0, a.dedup.size()); // el que redirige no registró nada
                igual(600 + 3, b.dedup.size());
                exigir(r.reconexiones() >= 2, "al menos las 2 conexiones que empezaron en el nodo 1 se movieron");
            }
        });
        prueba("ERROR 5 se reintenta con la misma entrada y no se duplica", () -> {
            try (NodoFalso a = falso(1)) {
                a.erroresDesde = 2; // los 2 sondeos pasan; los errores empiezan con la carga
                a.errores5.set(80);
                Generador g = new Generador(par(List.of(a.nodo()), 2, 16, 500, 60_000));
                Generador.Resultado r = g.ejecutar();
                igual(500L, r.confirmadas());
                exigir(r.reintentos() >= 1, "hubo reintentos: " + r.reintentos());
                igual(500 + 2, a.dedup.size());
                igual(0L, r.rechazadas());
            }
        });
        prueba("corte por tiempo: throughput parcial y proyección estimada", () -> {
            try (NodoFalso a = falso(1)) {
                a.retardoMs = 10; // un nodo lento: unas 100 por segundo por conexión
                Generador g = new Generador(par(List.of(a.nodo()), 2, 64, 100_000, 1000));
                Generador.Resultado r = g.ejecutar();
                igual(Generador.Corte.TIEMPO, r.corte());
                exigir(r.confirmadas() > 0 && r.confirmadas() < 100_000, "confirmadas = " + r.confirmadas());
                cerca(1.0, r.segundos(), 0.3, "segundos hasta el corte");
                cerca(r.confirmadas() / r.segundos(), r.throughput(), 1e-6, "throughput parcial");
                cerca(100_000 / r.throughput(), r.proyeccionSegundos(), 1e-3, "proyección");
                exigir(r.proyeccionSegundos() > 100, "la proyección supera lo medido: " + r.proyeccionSegundos());
            }
        });
        prueba("sin progreso: corte como ESTANCADA y sin proyección", () -> {
            try (NodoFalso a = falso(1)) {
                a.mudoTras = 2; // contesta los 2 sondeos y se calla
                Generador.Parametros p = new Generador.Parametros(List.of(a.nodo()), 2, 8, 1000, 60_000_000_000L, 1, 5000,
                        400_000_000L);
                Generador.Resultado r = new Generador(p).ejecutar();
                igual(Generador.Corte.ESTANCADA, r.corte());
                igual(0L, r.confirmadas());
                exigir(Double.isNaN(r.proyeccionSegundos()), "no hay proyección de una corrida estancada");
            }
        });
        prueba("el nodo muere a mitad de carga: se reconecta, reenvía sin duplicar y mide la recuperación", () -> {
            Map<String, Long> dedup = new ConcurrentHashMap<>();
            AtomicLong indice = new AtomicLong();
            try (NodoFalso a = new NodoFalso(1, dedup, indice); NodoFalso b = new NodoFalso(2, dedup, indice)) {
                Generador g = new Generador(par(List.of(a.nodo(), b.nodo()), 1, 8, 3000, 60_000));
                a.morirTras = 400;
                a.alMorir = () -> {
                    long t = System.nanoTime();
                    g.falla(t);
                    g.fallaConfirmada(t);
                };
                Generador.Resultado r = g.ejecutar();
                igual(3000L, r.confirmadas());
                exigir(a.muerto, "el nodo 1 debía morir");
                exigir(r.recuperacionNs() >= 0, "se midió la recuperación");
                exigir(r.recuperacionNs() < 5_000_000_000L, "recuperación " + r.recuperacionNs());
                exigir(r.reconexiones() >= 1, "reconexiones " + r.reconexiones());
                igual(3000 + 1, dedup.size()); // lo reenviado no se duplicó (más el sondeo)
                igual(0L, r.rechazadas());
                exigir(r.silencioMaxNs() > 0, "hay un silencio máximo");
            }
        });

        System.out.println();
        System.out.println(bien + " pruebas bien, " + mal + " mal");
        if (mal > 0) System.exit(1);
    }
}
