package mainserver.pasarela;

import mainserver.config.ClusterConfig;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pruebas de la pasarela web (docs/pasarela-web.md §9): 18 escenarios contra un nodo falso (un ServerSocket),
 * hablando HTTP crudo por socket. Se ejecutan con {@code ./build.sh run mainserver.pasarela.PasarelaTests}.
 */
public final class PasarelaTests {
    private PasarelaTests() {}

    // Vectores de pasarela-web.md §10
    static final String LOGIN_OK_B64 = "AAAAFREACDE1NzRhZDYyAwEAAAAAAAAAAA==";
    static final String PING_Y_STATE_REQ_HEX = "00000001020000000104";

    static int passed, failed;

    interface Cuerpo { void run() throws Exception; }

    static void test(String nombre, Cuerpo c) {
        long t0 = System.nanoTime();
        try {
            c.run();
            passed++;
            System.out.println("  ok   " + nombre + " (" + (System.nanoTime() - t0) / 1_000_000 + " ms)");
        } catch (Throwable t) {
            failed++;
            System.out.println("  FAIL " + nombre + ": " + t);
            t.printStackTrace(System.out);
        }
    }

    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    static void eq(Object esperado, Object real) {
        if (esperado == null ? real != null : !esperado.equals(real)) {
            throw new AssertionError("esperado <" + esperado + "> pero fue <" + real + ">");
        }
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    // ---------------------------------------------------------------- nodo falso

    /** Un ServerSocket que guarda las conexiones que recibe; la prueba lee y escribe en ellas a mano. */
    static final class NodoFalso implements Closeable {
        final ServerSocket ss;
        final BlockingQueue<Socket> conexiones = new LinkedBlockingQueue<>();

        NodoFalso() throws IOException {
            ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        Socket s = ss.accept();
                        s.setTcpNoDelay(true);
                        conexiones.add(s);
                    }
                } catch (IOException e) {
                    // cerrado
                }
            }, "nodo-falso");
            t.setDaemon(true);
            t.start();
        }

        int puerto() {
            return ss.getLocalPort();
        }

        Socket aceptar() throws InterruptedException {
            Socket s = conexiones.poll(3, TimeUnit.SECONDS);
            check(s != null, "el nodo falso no recibió la conexión de la pasarela");
            return s;
        }

        @Override
        public void close() throws IOException {
            ss.close();
            for (Socket s : conexiones) s.close();
        }
    }

    static byte[] leerN(Socket s, int n, int plazoMs) throws IOException {
        s.setSoTimeout(plazoMs);
        InputStream in = s.getInputStream();
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int k = in.read(b, off, n - off);
            if (k < 0) throw new IOException("el socket se cerró tras " + off + " de " + n + " bytes");
            off += k;
        }
        return b;
    }

    /** true si el otro lado cerró la conexión (lectura devuelve -1 o falla) dentro del plazo. */
    static boolean cerrado(Socket s, int plazoMs) throws IOException {
        s.setSoTimeout(plazoMs);
        try {
            return s.getInputStream().read() < 0;
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    // ---------------------------------------------------------------- pasarela bajo prueba

    static int puertoLibre() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    static final class Banco implements Closeable {
        final Pasarela pasarela;
        final Path estatica;
        final int muerto;

        Banco(NodoFalso nodo, String... extras) throws IOException {
            muerto = puertoLibre();
            Properties p = new Properties();
            // Nodo 1 (y 3, 4) apuntan al nodo falso; el 2, a un puerto donde no escucha nadie.
            for (int id : new int[] {1, 3, 4}) {
                p.setProperty("node." + id, "127.0.0.1:" + nodo.puerto() + ":1:" + nodo.puerto());
            }
            p.setProperty("node.2", "127.0.0.1:" + muerto + ":1:" + muerto);
            p.setProperty("client.connect.timeout", "3000");
            p.setProperty("client.request.timeout", "5000");
            for (int i = 0; i + 1 < extras.length; i += 2) p.setProperty(extras[i], extras[i + 1]);
            estatica = Files.createTempDirectory("pasarela-estatica");
            Files.writeString(estatica.resolve("index.html"), "<!doctype html><title>Dog</title><p>hola\n");
            pasarela = new Pasarela(ClusterConfig.from(p), 0, estatica, "127.0.0.1");
            pasarela.iniciar();
        }

        int puerto() {
            return pasarela.puerto();
        }

        @Override
        public void close() throws IOException {
            pasarela.close();
            try (var f = Files.list(estatica)) {
                for (Path x : (Iterable<Path>) f::iterator) Files.deleteIfExists(x);
            }
            Files.deleteIfExists(estatica);
        }
    }

    // ---------------------------------------------------------------- cliente HTTP crudo

    static final class Resp {
        int estado;
        final Map<String, String> cab = new HashMap<>();
        byte[] cuerpo = new byte[0];

        String texto() {
            return new String(cuerpo, StandardCharsets.UTF_8);
        }
    }

    static String lineaAscii(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            b.write(c);
        }
        if (c < 0 && b.size() == 0) return null;
        String s = b.toString(StandardCharsets.ISO_8859_1);
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    static Resp leerCabecera(InputStream in, Resp r) throws IOException {
        String sl = lineaAscii(in);
        check(sl != null && sl.startsWith("HTTP/1.1 "), "línea de estado inválida: " + sl);
        r.estado = Integer.parseInt(sl.substring(9, 12));
        String l;
        while ((l = lineaAscii(in)) != null && !l.isEmpty()) {
            int i = l.indexOf(':');
            r.cab.put(l.substring(0, i).toLowerCase(Locale.ROOT), l.substring(i + 1).trim());
        }
        return r;
    }

    /** Envía una petición cruda, con el cuerpo opcional, y lee la respuesta hasta el fin de la conexión. */
    static Resp http(int puerto, String metodo, String ruta, String[] cabeceras, byte[] cuerpo) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), puerto)) {
            s.setSoTimeout(10_000);
            StringBuilder sb = new StringBuilder(metodo + " " + ruta + " HTTP/1.1\r\nHost: 127.0.0.1:" + puerto + "\r\n");
            if (cuerpo != null) sb.append("Content-Length: ").append(cuerpo.length).append("\r\n");
            if (cabeceras != null) for (String h : cabeceras) sb.append(h).append("\r\n");
            sb.append("\r\n");
            OutputStream out = s.getOutputStream();
            try {
                out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
                if (cuerpo != null) out.write(cuerpo);
                out.flush();
            } catch (IOException e) {
                // la pasarela pudo responder y cerrar antes de leer todo el cuerpo (413): se lee la respuesta igual
            }
            InputStream in = new BufferedInputStream(s.getInputStream());
            Resp r = leerCabecera(in, new Resp());
            r.cuerpo = in.readAllBytes();
            String cl = r.cab.get("content-length");
            if (cl != null) eq(Integer.parseInt(cl), r.cuerpo.length);
            eq("close", r.cab.get("connection"));
            return r;
        }
    }

    static Resp http(int puerto, String metodo, String ruta) throws IOException {
        return http(puerto, metodo, ruta, null, null);
    }

    /** Un flujo SSE ya abierto contra /api/conectar. */
    static final class Sse implements Closeable {
        final Socket socket;
        final InputStream in;
        final Resp cabecera = new Resp();
        String id;

        Sse(int puerto, String ruta) throws IOException {
            socket = new Socket(InetAddress.getLoopbackAddress(), puerto);
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(("GET " + ruta + " HTTP/1.1\r\nHost: 127.0.0.1:" + puerto + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            in = new BufferedInputStream(socket.getInputStream());
            leerCabecera(in, cabecera);
        }

        static Sse abrir(int puerto, int nodo, String tipo) throws IOException {
            Sse s = new Sse(puerto, "/api/conectar?nodo=" + nodo + "&puerto=" + tipo);
            eq(200, s.cabecera.estado);
            eq("text/event-stream", s.cabecera.cab.get("content-type"));
            eq("close", s.cabecera.cab.get("connection"));
            check(!s.cabecera.cab.containsKey("content-length"), "el SSE no lleva Content-Length");
            String[] ev = s.siguiente(5000);
            check(ev != null && ev[0].equals("abierto"), "se esperaba el evento abierto");
            check(ev[1].matches("[0-9a-f]{32}"), "idTúnel inválido: " + ev[1]);
            s.id = ev[1];
            return s;
        }

        /** {nombre, datos} de un evento, {":", texto} de un comentario, o null al fin del flujo. */
        String[] siguiente(int plazoMs) throws IOException {
            socket.setSoTimeout(plazoMs);
            String nombre = null, datos = null;
            while (true) {
                String l = lineaAscii(in);
                if (l == null) return null;
                if (l.startsWith(":")) return new String[] {":", l.substring(1).trim()};
                if (l.isEmpty()) {
                    if (nombre != null) return new String[] {nombre, datos};
                    continue;
                }
                if (l.startsWith("event: ")) nombre = l.substring(7);
                else if (l.startsWith("data: ")) datos = l.substring(6);
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    // ---------------------------------------------------------------- escenarios

    public static void main(String[] args) throws Exception {
        System.out.println("PasarelaTests (docs/pasarela-web.md §9)");

        test("1  GET / sirve index.html", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n)) {
                Resp r = http(b.puerto(), "GET", "/");
                eq(200, r.estado);
                check(r.cab.get("content-type").startsWith("text/html"), "tipo: " + r.cab.get("content-type"));
                eq(Files.readString(b.estatica.resolve("index.html")), r.texto());
                eq("no-store", r.cab.get("cache-control"));
            }
        });

        test("2  GET /../AGENTS.md y /%2e%2e/x dan 404", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n)) {
                eq(404, http(b.puerto(), "GET", "/../AGENTS.md").estado);
                eq(404, http(b.puerto(), "GET", "/%2e%2e/x").estado);
                eq(404, http(b.puerto(), "GET", "/api/otra").estado);
                eq(404, http(b.puerto(), "GET", "/a%5cb.js").estado);
                eq(404, http(b.puerto(), "GET", "/noexiste.js").estado);
                eq(404, http(b.puerto(), "GET", "/index.txt").estado);
            }
        });

        test("3  GET /api/config", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n)) {
                Resp r = http(b.puerto(), "GET", "/api/config");
                eq(200, r.estado);
                check(r.cab.get("content-type").startsWith("text/plain"), "tipo");
                eq("nodos=1,2,3,4\nclient.connect.timeout=3000\nclient.request.timeout=5000\n", r.texto());
            }
        });

        test("4  conectar a un nodo que no escucha da 502", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n)) {
                eq(502, http(b.puerto(), "GET", "/api/conectar?nodo=2&puerto=clientes").estado);
            }
        });

        test("5  nodo=9 y puerto=consenso dan 400", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n)) {
                eq(400, http(b.puerto(), "GET", "/api/conectar?nodo=9&puerto=clientes").estado);
                eq(400, http(b.puerto(), "GET", "/api/conectar?nodo=1&puerto=consenso").estado);
                eq(400, http(b.puerto(), "GET", "/api/conectar?nodo=1").estado);
                eq(400, http(b.puerto(), "GET", "/api/conectar?nodo=x&puerto=clientes").estado);
            }
        });

        test("6  PING+STATE_REQ en un write: abierto y dos eventos trama", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                nodo.getOutputStream().write(hex(PING_Y_STATE_REQ_HEX));
                nodo.getOutputStream().flush();
                eq(List.of("trama", "AAAAAQI="), Arrays.asList(sse.siguiente(3000)));
                eq(List.of("trama", "AAAAAQQ="), Arrays.asList(sse.siguiente(3000)));
            }
        });

        test("7  una trama en 3 write da un solo evento trama", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                byte[] trama = java.util.Base64.getDecoder().decode(LOGIN_OK_B64);
                OutputStream o = nodo.getOutputStream();
                o.write(trama, 0, 2);
                o.flush();
                Thread.sleep(150);
                o.write(trama, 2, 7);
                o.flush();
                Thread.sleep(150);
                o.write(trama, 9, trama.length - 9);
                o.flush();
                eq(List.of("trama", LOGIN_OK_B64), Arrays.asList(sse.siguiente(3000)));
                // y después nada más que latidos o nada: no hay un segundo evento trama
                String[] otro = null;
                try {
                    otro = sse.siguiente(300);
                } catch (SocketTimeoutException esperado) {
                    // sin más eventos
                }
                check(otro == null, "no debía haber otro evento");
            }
        });

        test("8  POST de PING+STATE_REQ da 204 y el nodo recibe los 10 bytes", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                Resp r = http(b.puerto(), "POST", "/api/tunel/" + sse.id,
                        new String[] {"Content-Type: application/octet-stream"}, hex(PING_Y_STATE_REQ_HEX));
                eq(204, r.estado);
                eq(PING_Y_STATE_REQ_HEX, toHex(leerN(nodo, 10, 3000)));
            }
        });

        test("9  POST con trama truncada da 400 y el nodo no recibe nada", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                eq(400, http(b.puerto(), "POST", "/api/tunel/" + sse.id, null, hex("0000000502")).estado);
                eq(400, http(b.puerto(), "POST", "/api/tunel/" + sse.id, null, hex("00000000")).estado); // largo 0
                eq(400, http(b.puerto(), "POST", "/api/tunel/" + sse.id, null, new byte[0]).estado);
                // una trama buena seguida de una truncada tampoco se escribe a medias
                eq(400, http(b.puerto(), "POST", "/api/tunel/" + sse.id, null, hex("00000001020000000504")).estado);
                nodo.setSoTimeout(400);
                try {
                    int x = nodo.getInputStream().read();
                    throw new AssertionError("el nodo recibió datos: " + x);
                } catch (SocketTimeoutException esperado) {
                    // nada recibido
                }
            }
        });

        test("10 POST de web.maxBody+1 bytes da 413", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                eq(413, http(b.puerto(), "POST", "/api/tunel/" + sse.id, null, new byte[2097152 + 1]).estado);
                eq(0, nodo.getInputStream().available());
            }
        });

        test("11 POST con Origin ajeno da 403", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                eq(403, http(b.puerto(), "POST", "/api/tunel/" + sse.id, new String[] {"Origin: http://otro"},
                        hex(PING_Y_STATE_REQ_HEX)).estado);
                eq(403, http(b.puerto(), "GET", "/", new String[] {"Origin: http://otro"}, null).estado);
                // el mismo origen sí pasa
                eq(204, http(b.puerto(), "POST", "/api/tunel/" + sse.id,
                        new String[] {"Origin: http://127.0.0.1:" + b.puerto()}, hex(PING_Y_STATE_REQ_HEX)).estado);
                eq(PING_Y_STATE_REQ_HEX, toHex(leerN(nodo, 10, 3000)));
            }
        });

        test("12 el nodo cierra: evento cerrado nodo y luego 404", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                nodo.close();
                eq(List.of("cerrado", "nodo"), Arrays.asList(sse.siguiente(3000)));
                eq(404, http(b.puerto(), "POST", "/api/tunel/" + sse.id, null, hex(PING_Y_STATE_REQ_HEX)).estado);
            }
        });

        test("13 el cliente cierra el SSE: el nodo ve el cierre en menos de 1 s", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n)) {
                Sse sse = Sse.abrir(b.puerto(), 1, "clientes");
                Socket nodo = n.aceptar();
                String id = sse.id;
                long t0 = System.nanoTime();
                sse.close();
                check(cerrado(nodo, 1000), "el nodo no vio el cierre");
                check(System.nanoTime() - t0 < 1_000_000_000L, "tardó más de 1 s");
                eq(404, http(b.puerto(), "POST", "/api/tunel/" + id, null, hex(PING_Y_STATE_REQ_HEX)).estado);
            }
        });

        test("14 DELETE: 204, evento cerrado cliente y el nodo ve el cierre", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                eq(204, http(b.puerto(), "DELETE", "/api/tunel/" + sse.id).estado);
                eq(List.of("cerrado", "cliente"), Arrays.asList(sse.siguiente(3000)));
                check(cerrado(nodo, 1000), "el nodo no vio el cierre");
                eq(404, http(b.puerto(), "DELETE", "/api/tunel/" + sse.id).estado);
            }
        });

        test("15 30 s sin tramas con web.heartbeat=1000: al menos 25 latidos", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n, "web.heartbeat", "1000");
                 Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                n.aceptar();
                long fin = System.nanoTime() + 30_000_000_000L;
                int latidos = 0;
                while (true) {
                    long resto = (fin - System.nanoTime()) / 1_000_000L;
                    if (resto <= 0) break;
                    String[] ev;
                    try {
                        ev = sse.siguiente((int) resto);
                    } catch (SocketTimeoutException e) {
                        break;
                    }
                    check(ev != null, "el SSE se cerró");
                    check(ev[0].equals(":") && ev[1].equals("latido"), "evento inesperado: " + Arrays.toString(ev));
                    latidos++;
                }
                System.out.println("       latidos recibidos: " + latidos);
                check(latidos >= 25, "solo " + latidos + " latidos");
            }
        });

        test("16 web.maxTunnels+1 túneles: el último recibe 503", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n, "web.maxTunnels", "3")) {
                List<Sse> abiertos = new ArrayList<>();
                try {
                    for (int i = 0; i < 3; i++) abiertos.add(Sse.abrir(b.puerto(), 1, i % 2 == 0 ? "clientes" : "archivos"));
                    eq(503, http(b.puerto(), "GET", "/api/conectar?nodo=1&puerto=clientes").estado);
                    // al cerrar uno, vuelve a haber lugar
                    eq(204, http(b.puerto(), "DELETE", "/api/tunel/" + abiertos.get(0).id).estado);
                    abiertos.add(Sse.abrir(b.puerto(), 1, "clientes"));
                } finally {
                    for (Sse s : abiertos) s.close();
                }
            }
        });

        test("17 dos POST simultáneos de 1 MiB: el nodo recibe una trama entera y luego la otra", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                int total = 1 << 20; // cada cuerpo mide 1 MiB: una trama de largo 1048572
                byte[] a = trama(total, (byte) 0xAA), c = trama(total, (byte) 0xCC);
                CountDownLatch salida = new CountDownLatch(1);
                int[] estados = new int[2];
                Thread[] hilos = new Thread[2];
                byte[][] cuerpos = {a, c};
                for (int i = 0; i < 2; i++) {
                    final int k = i;
                    hilos[i] = new Thread(() -> {
                        try {
                            salida.await();
                            estados[k] = http(b.puerto(), "POST", "/api/tunel/" + sse.id, null, cuerpos[k]).estado;
                        } catch (Exception e) {
                            estados[k] = -1;
                        }
                    });
                    hilos[i].start();
                }
                salida.countDown();
                byte[] recibido = leerN(nodo, 2 * total, 10_000);
                for (Thread h : hilos) h.join(10_000);
                eq(204, estados[0]);
                eq(204, estados[1]);
                byte[] primero = Arrays.copyOfRange(recibido, 0, total), segundo = Arrays.copyOfRange(recibido, total, 2 * total);
                boolean ac = Arrays.equals(primero, a) && Arrays.equals(segundo, c);
                boolean ca = Arrays.equals(primero, c) && Arrays.equals(segundo, a);
                check(ac || ca, "las dos tramas llegaron mezcladas");
            }
        });

        test("19 §3: 405, 411, 431 y Origin con Host ausente", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                n.aceptar();
                eq(405, http(b.puerto(), "PUT", "/").estado);
                eq(405, http(b.puerto(), "GET", "/api/tunel/" + sse.id).estado);
                eq(411, crudo(b.puerto(), "POST /api/tunel/" + sse.id + " HTTP/1.1\r\nHost: x\r\n\r\n").estado);
                eq(411, crudo(b.puerto(), "POST /api/tunel/" + sse.id
                        + " HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n").estado);
                eq(431, crudo(b.puerto(), "GET / HTTP/1.1\r\nHost: x\r\nX-Relleno: " + "a".repeat(9000) + "\r\n\r\n").estado);
                eq(403, crudo(b.puerto(), "GET / HTTP/1.1\r\nOrigin: http://x\r\n\r\n").estado);
            }
        });

        test("20 §5: un largo fuera de rango del nodo cierra el túnel con motivo protocolo", () -> {
            try (NodoFalso n = new NodoFalso(); Banco b = new Banco(n); Sse sse = Sse.abrir(b.puerto(), 1, "clientes")) {
                Socket nodo = n.aceptar();
                nodo.getOutputStream().write(hex("0000000001"));
                nodo.getOutputStream().flush();
                eq(List.of("cerrado", "protocolo"), Arrays.asList(sse.siguiente(3000)));
                check(cerrado(nodo, 1000), "el nodo no vio el cierre");
            }
        });

        System.out.println();
        System.out.println(passed + " pasaron, " + failed + " fallaron");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** Envía bytes ASCII crudos tal cual (sin añadir cabeceras) y lee la respuesta. */
    static Resp crudo(int puerto, String peticion) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), puerto)) {
            s.setSoTimeout(10_000);
            try {
                s.getOutputStream().write(peticion.getBytes(StandardCharsets.ISO_8859_1));
                s.getOutputStream().flush();
            } catch (IOException e) {
                // respuesta anticipada
            }
            InputStream in = new BufferedInputStream(s.getInputStream());
            Resp r = leerCabecera(in, new Resp());
            r.cuerpo = in.readAllBytes();
            return r;
        }
    }

    /** Una trama de {@code total} bytes en total (4 de largo, 1 de tipo y el resto de carga con el relleno). */
    static byte[] trama(int total, byte relleno) {
        byte[] t = new byte[total];
        int largo = total - 4;
        t[0] = (byte) (largo >>> 24);
        t[1] = (byte) (largo >>> 16);
        t[2] = (byte) (largo >>> 8);
        t[3] = (byte) largo;
        t[4] = 0x20;
        Arrays.fill(t, 5, total, relleno);
        return t;
    }

    static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
