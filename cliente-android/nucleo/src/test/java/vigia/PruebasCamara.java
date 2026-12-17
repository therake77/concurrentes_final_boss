package vigia;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import vigia.nucleo.FotoCamara;
import vigia.nucleo.ServidorCamara;
import vigia.nucleo.UltimoFrame;

/** Servidor HTTP de la cámara del celular (D-28) y su último frame: mismo contrato que camara-web-cpp. */
final class PruebasCamara {
    private PruebasCamara() {}

    private static final String CAB_VIDEO = "HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame"
            + "\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n";
    private static final Pattern LARGO_PARTE = Pattern.compile(
            "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: (\\d+)\r\n\r\n");

    /** JPEG falso: {@code FF D8}, bytes al azar y {@code FF D9}. */
    private static byte[] jpeg(int semilla, int n) {
        byte[] b = new byte[n];
        new Random(semilla).nextBytes(b);
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[n - 2] = (byte) 0xFF;
        b[n - 1] = (byte) 0xD9;
        return b;
    }

    private static String cabSimple(String estado, String cuerpo) {
        return "HTTP/1.0 " + estado + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                + cuerpo.getBytes(StandardCharsets.UTF_8).length + "\r\nConnection: close\r\n\r\n";
    }

    private static String cabJpeg(int largo) {
        return "HTTP/1.0 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + largo
                + "\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\n\r\n";
    }

    /** Lee hasta la línea vacía inclusive. */
    private static String hastaLineaVacia(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int n = 0;
        while (true) {
            int c = in.read();
            if (c < 0) throw new EOFException("cerró tras " + b.size() + " bytes: " + b.toString(StandardCharsets.UTF_8));
            b.write(c);
            n++;
            byte[] a = b.toByteArray();
            if (n >= 4 && a[n - 4] == '\r' && a[n - 3] == '\n' && a[n - 2] == '\r' && a[n - 1] == '\n') {
                return b.toString(StandardCharsets.UTF_8);
            }
            if (n > 64 * 1024) throw new IOException("cabecera sin fin");
        }
    }

    /** Una conexión de prueba al servidor: envía el pedido tal cual y lee la respuesta. */
    private static final class Cliente implements AutoCloseable {
        final Socket s = new Socket();
        InputStream in;

        Cliente(int puerto, String pedido) throws IOException {
            this(puerto, pedido, 0);
        }

        /** {@code bufer} > 0 achica el búfer de recepción (un cliente que lee poco). */
        Cliente(int puerto, String pedido, int bufer) throws IOException {
            if (bufer > 0) s.setReceiveBufferSize(bufer);
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), puerto), 2000);
            s.setSoTimeout(5000);
            in = new BufferedInputStream(s.getInputStream());
            if (pedido != null) enviar(pedido);
        }

        void enviar(String texto) throws IOException {
            s.getOutputStream().write(texto.getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
        }

        String cabecera() throws IOException {
            return hastaLineaVacia(in);
        }

        /** Una parte del MJPEG: comprueba su cabecera exacta y el CRLF final; devuelve el JPEG. */
        byte[] parte() throws IOException {
            String cab = hastaLineaVacia(in);
            Matcher m = LARGO_PARTE.matcher(cab);
            T.cierto(m.matches(), "cabecera de parte: " + cab);
            int largo = Integer.parseInt(m.group(1));
            byte[] j = in.readNBytes(largo);
            T.igual(largo, j.length, "parte completa");
            T.igual("\r\n", new String(in.readNBytes(2), StandardCharsets.US_ASCII), "CRLF tras el JPEG");
            return j;
        }

        /** Todo hasta el cierre. */
        byte[] resto() throws IOException {
            return in.readAllBytes();
        }

        /** Sin respuesta: el servidor cierra (fin de flujo o RST) sin enviar nada. */
        void cerradoSinRespuesta() throws IOException {
            try {
                int c = in.read();
                T.igual(-1, c, "cerró sin responder");
            } catch (SocketTimeoutException e) {
                throw new AssertionError("el servidor no cerró la conexión");
            } catch (IOException e) {
                // RST: también cerró sin responder
            }
        }

        @Override
        public void close() throws IOException {
            s.close();
        }
    }

    /** Respuesta completa a un pedido crudo: cabecera (hasta la línea vacía) y cuerpo. */
    private static String[] pedir(int puerto, String pedido, byte[][] cuerpo) throws IOException {
        try (Cliente c = new Cliente(puerto, pedido)) {
            byte[] todo = c.resto();
            String texto = new String(todo, StandardCharsets.ISO_8859_1);
            int fin = texto.indexOf("\r\n\r\n");
            T.cierto(fin > 0, "respuesta sin cabecera: " + texto);
            if (cuerpo != null) cuerpo[0] = Arrays.copyOfRange(todo, fin + 4, todo.length);
            return new String[] {texto.substring(0, fin + 4),
                new String(todo, fin + 4, todo.length - fin - 4, StandardCharsets.UTF_8)};
        }
    }

    private static String[] get(int puerto, String ruta) throws IOException {
        return pedir(puerto, "GET " + ruta + " HTTP/1.0\r\nHost: x\r\nUser-Agent: prueba\r\n\r\n", null);
    }

    private static byte[] shot(int puerto, String ruta) throws IOException {
        byte[][] cuerpo = new byte[1][];
        String[] r = pedir(puerto, "GET " + ruta + " HTTP/1.0\r\nHost: x\r\n\r\n", cuerpo);
        T.igual(cabJpeg(cuerpo[0].length), r[0], "cabecera de " + ruta);
        return cuerpo[0];
    }

    private static ServidorCamara iniciado(UltimoFrame u, int esperaMs, int plazoCabeceraMs, int plazoEscrituraMs)
            throws IOException {
        ServidorCamara srv = new ServidorCamara(u, esperaMs, plazoCabeceraMs, plazoEscrituraMs);
        srv.iniciar(0);
        return srv;
    }

    private static ServidorCamara iniciado(UltimoFrame u) throws IOException {
        return iniciado(u, 300, 2000, 5000);
    }

    static void correr() {
        T.caso("UltimoFrame: numeración, espera con plazo, aviso entre hilos y limpiar", () -> {
            UltimoFrame u = new UltimoFrame();
            T.igual(null, u.ultimo(), "sin frame al empezar");
            T.igual(0L, u.numero(), "número inicial");
            T.igual("arrancando", u.estado(), "estado inicial");
            long t = System.nanoTime();
            T.igual(null, u.esperarDespuesDe(0, 60), "vence sin frames");
            T.cierto(System.nanoTime() - t >= 50_000_000L, "esperó el plazo");
            byte[] a = jpeg(1, 100);
            u.publicar(a);
            UltimoFrame.Frame f = u.esperarDespuesDe(0, 0);
            T.igual(1L, f.numero, "primer número");
            T.cierto(f.jpeg == a, "sin copiar el arreglo");
            T.cierto(u.ultimo() == f, "ultimo()");
            T.igual(null, u.esperarDespuesDe(1, 30), "nada después del 1");
            byte[] b = jpeg(2, 100);
            Thread otro = new Thread(() -> {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
                u.publicar(b);
            });
            otro.start();
            t = System.nanoTime();
            f = u.esperarDespuesDe(1, 3000);
            T.cierto(f != null && f.numero == 2 && f.jpeg == b, "despertó con el 2");
            T.cierto(System.nanoTime() - t < 2_000_000_000L, "sin esperar el plazo entero");
            otro.join();
            u.publicar(jpeg(3, 100));
            u.publicar(jpeg(4, 100));
            T.igual(4L, u.esperarDespuesDe(1, 0).numero, "el más reciente, saltando intermedios");
            u.limpiar("cámara detenida");
            T.igual(null, u.ultimo(), "limpio");
            T.igual(4L, u.numero(), "limpiar no toca la numeración");
            T.igual("cámara detenida", u.estado(), "estado de limpiar");
            T.igual(null, u.esperarDespuesDe(0, 30), "sin frame tras limpiar");
            u.publicar(jpeg(5, 100));
            T.igual(5L, u.esperarDespuesDe(4, 0).numero, "sigue numerando");
            u.estado("capturando");
            T.igual("capturando", u.estado(), "estado()");
            try {
                u.publicar(null);
                throw new AssertionError("aceptó null");
            } catch (NullPointerException e) {
                // bien
            }
        });

        T.caso("/shot.jpg: los bytes publicados con las cabeceras exactas; FotoCamara lo lee", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                T.cierto(srv.escuchando() && srv.puerto() > 0, "escucha");
                byte[] j = jpeg(7, 30_000);
                u.publicar(j);
                T.igual(j, shot(srv.puerto(), "/shot.jpg"), "cuerpo");
                T.igual(j, FotoCamara.tomar("http://127.0.0.1:" + srv.puerto() + "/video", 2000), "FotoCamara");
                byte[] k = jpeg(8, 200_000);
                u.publicar(k);
                T.igual(k, shot(srv.puerto(), "/shot.jpg"), "el último");
            }
        });

        T.caso("/shot.jpg sin frames: 503 con el estado; si llega uno a tiempo, 200", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                long t = System.nanoTime();
                String[] r = get(srv.puerto(), "/shot.jpg");
                T.cierto(System.nanoTime() - t >= 250_000_000L, "esperó antes del 503");
                T.igual(cabSimple("503 Service Unavailable", "sin frames: arrancando\n"), r[0], "cabecera");
                T.igual("sin frames: arrancando\n", r[1], "cuerpo");
            }
            try (ServidorCamara srv = iniciado(u, 3000, 2000, 5000);
                    Cliente c = new Cliente(srv.puerto(), "GET /shot.jpg HTTP/1.0\r\n\r\n")) {
                Thread.sleep(150);
                byte[] j = jpeg(9, 5000);
                u.publicar(j);
                T.igual(cabJpeg(j.length), c.cabecera(), "cabecera");
                T.igual(j, c.resto(), "llegó durante la espera");
            }
        });

        T.caso("limpiar: /shot.jpg vuelve a dar 503 hasta el siguiente frame", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                u.publicar(jpeg(10, 1000));
                shot(srv.puerto(), "/shot.jpg");
                u.limpiar("cámara detenida");
                String[] r = get(srv.puerto(), "/shot.jpg");
                T.igual(cabSimple("503 Service Unavailable", "sin frames: cámara detenida\n"), r[0], "cabecera");
                T.igual("sin frames: cámara detenida\n", r[1], "cuerpo");
                byte[] j = jpeg(11, 1000);
                u.publicar(j);
                T.igual(j, shot(srv.puerto(), "/shot.jpg"), "de nuevo con frame");
            }
        });

        T.caso("/video: cabecera exacta, el frame actual primero y luego cada frame nuevo", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                for (int i = 0; i < 3; i++) u.publicar(jpeg(20 + i, 500));
                byte[] actual = jpeg(23, 40_000);
                u.publicar(actual);
                try (Cliente c = new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\nHost: x\r\n\r\n")) {
                    T.igual(CAB_VIDEO, c.cabecera(), "cabecera");
                    T.igual(actual, c.parte(), "primero el más reciente");
                    for (int i = 0; i < 6; i++) {
                        byte[] j = jpeg(30 + i, 1000 + 37_000 * i);
                        u.publicar(j);
                        T.igual(j, c.parte(), "parte " + i);
                    }
                    T.igual(1, srv.clientes(), "un cliente");
                }
            }
        });

        T.caso("/video: un cliente lento recibe el más reciente y se salta los intermedios", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u);
                    Cliente c = new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\n\r\n", 4096)) {
                T.igual(CAB_VIDEO, c.cabecera(), "cabecera");
                byte[] grande = jpeg(36, 4_000_000);
                u.publicar(grande);
                Thread.sleep(200); // el servidor queda escribiendo el grande: el cliente no lee
                for (int i = 0; i < 3; i++) u.publicar(jpeg(37 + i, 1000));
                T.igual(grande, c.parte(), "el grande completo");
                T.igual(u.ultimo().jpeg, c.parte(), "luego el último, sin los dos intermedios");
            }
        });

        T.caso("un cliente que corta a la mitad no tumba el servidor", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                u.publicar(jpeg(40, 1_000_000));
                try (Cliente c = new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\n\r\n")) {
                    c.cabecera();
                    c.in.readNBytes(5000);
                    c.s.setSoLinger(true, 0); // RST al cerrar
                }
                for (int i = 0; i < 3; i++) u.publicar(jpeg(41 + i, 300_000));
                T.esperar("se libera la conexión cortada", 3000, () -> srv.clientes() == 0);
                try (Cliente c = new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\n\r\n")) {
                    T.igual(CAB_VIDEO, c.cabecera(), "cabecera");
                    c.parte();
                    byte[] j = jpeg(45, 2000);
                    u.publicar(j);
                    T.igual(j, c.parte(), "el siguiente se atiende");
                }
                T.igual(u.ultimo().jpeg, shot(srv.puerto(), "/shot.jpg"), "y /shot.jpg también");
            }
        });

        T.caso("/video abierto sin frames: si el cliente cierra, se libera su lugar", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                try (Cliente c = new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\n\r\n")) {
                    T.igual(CAB_VIDEO, c.cabecera(), "cabecera");
                    T.igual(1, srv.clientes(), "conectado");
                }
                T.esperar("se libera sin que lleguen frames", 3000, () -> srv.clientes() == 0);
            }
        });

        T.caso("404, 405 y 400; la consulta no cuenta en la ruta", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                int p = srv.puerto();
                String[] r = get(p, "/nada");
                T.igual(cabSimple("404 Not Found", "rutas: /video, /shot.jpg\n"), r[0], "404");
                T.igual("rutas: /video, /shot.jpg\n", r[1], "cuerpo 404");
                T.igual("HTTP/1.0 404 Not Found", get(p, "/video/")[0].split("\r\n")[0], "/video/");
                r = pedir(p, "POST /video HTTP/1.0\r\nContent-Length: 4\r\n\r\nhola", null);
                T.igual(cabSimple("405 Method Not Allowed", "solo GET\n"), r[0], "405");
                T.igual("solo GET\n", r[1], "cuerpo 405");
                T.igual("HTTP/1.0 405 Method Not Allowed",
                        pedir(p, "HEAD /shot.jpg HTTP/1.0\r\n\r\n", null)[0].split("\r\n")[0], "HEAD");
                for (String malo : new String[] {"hola\r\n\r\n", "GET video HTTP/1.1\r\n\r\n", "GET /video\r\n\r\n",
                    "GET  /video HTTP/1.0\r\n\r\n", "GET /video HTTPS\r\n\r\n", " /video HTTP/1.0\r\n\r\n",
                    "GET ?x=1 HTTP/1.0\r\n\r\n"}) {
                    r = pedir(p, malo, null);
                    T.igual(cabSimple("400 Bad Request", "pedido inválido\n"), r[0], "400 para " + malo.trim());
                    T.igual("pedido inválido\n", r[1], "cuerpo 400");
                }
                byte[] j = jpeg(50, 3000);
                u.publicar(j);
                T.igual(j, shot(p, "/shot.jpg?x=1"), "?x=1");
                T.igual(j, shot(p, "/shot.jpg#a"), "#a");
                T.igual(j, pedirCuerpo(p, "GET /shot.jpg HTTP/1.0\n\n"), "cabecera con \\n solos");
                try (Cliente c = new Cliente(p, "GET /video?t=123#x HTTP/1.1\r\nHost: x\r\n\r\n")) {
                    T.igual(CAB_VIDEO, c.cabecera(), "/video con consulta");
                    T.igual(j, c.parte(), "parte");
                }
                T.igual("HTTP/1.0 200 OK", get(p, "/?x=1")[0].split("\r\n")[0], "/ con consulta");
            }
        });

        T.caso("/ da el estado, los frames y los clientes", () -> {
            UltimoFrame u = new UltimoFrame();
            try (ServidorCamara srv = iniciado(u)) {
                u.estado("capturando 640x480");
                u.publicar(jpeg(60, 100));
                u.publicar(jpeg(61, 100));
                String[] r = get(srv.puerto(), "/");
                String cuerpo = "camara-celular: capturando 640x480\nframes: 2\nclientes: 1\n"
                        + "rutas: /video (MJPEG), /shot.jpg\n";
                T.igual(cabSimple("200 OK", cuerpo), r[0], "cabecera");
                T.igual(cuerpo, r[1], "cuerpo");
            }
        });

        T.caso("el cliente 17 recibe 503 demasiados clientes; al irse uno entra otro", () -> {
            UltimoFrame u = new UltimoFrame();
            byte[] j = jpeg(70, 2000);
            u.publicar(j);
            List<Cliente> abiertos = new ArrayList<>();
            try (ServidorCamara srv = iniciado(u)) {
                for (int i = 0; i < ServidorCamara.MAX_CLIENTES; i++) {
                    abiertos.add(new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\n\r\n"));
                }
                for (Cliente c : abiertos) {
                    T.igual(CAB_VIDEO, c.cabecera(), "atendido");
                    T.igual(j, c.parte(), "con el frame");
                }
                T.igual(16, srv.clientes(), "dieciséis");
                String[] r = get(srv.puerto(), "/shot.jpg");
                T.igual(cabSimple("503 Service Unavailable", "demasiados clientes\n"), r[0], "503");
                T.igual("demasiados clientes\n", r[1], "cuerpo");
                T.igual(16, srv.clientes(), "siguen dieciséis");
                abiertos.remove(0).close();
                T.esperar("se va uno", 3000, () -> srv.clientes() == 15);
                T.igual(j, shot(srv.puerto(), "/shot.jpg"), "entra otro");
            } finally {
                for (Cliente c : abiertos) c.close();
            }
        });

        T.caso("cabecera de más de 16 KiB o fuera de plazo: se cierra sin responder", () -> {
            UltimoFrame u = new UltimoFrame();
            u.publicar(jpeg(80, 100));
            try (ServidorCamara srv = iniciado(u, 300, 300, 5000)) {
                char[] largo = new char[ServidorCamara.MAX_CABECERA + 4000];
                Arrays.fill(largo, 'a');
                try (Cliente c = new Cliente(srv.puerto(), null)) {
                    try {
                        c.enviar("GET /" + new String(largo) + " HTTP/1.0\r\n\r\n");
                    } catch (IOException e) {
                        // el servidor ya cortó
                    }
                    c.cerradoSinRespuesta();
                }
                long t = System.nanoTime();
                try (Cliente c = new Cliente(srv.puerto(), "GET /shot.jpg HTTP/1.0\r\nHost: x\r\n")) {
                    c.cerradoSinRespuesta();
                }
                long ms = (System.nanoTime() - t) / 1_000_000;
                T.cierto(ms >= 250 && ms < 2000, "cortó por el plazo de cabecera: " + ms + " ms");
                T.esperar("sin conexiones", 2000, () -> srv.clientes() == 0);
                T.igual("HTTP/1.0 200 OK", get(srv.puerto(), "/")[0].split("\r\n")[0], "sigue atendiendo");
            }
        });

        T.caso("un cliente que no lee: lo corta el plazo de escritura; close() no se cuelga", () -> {
            UltimoFrame u = new UltimoFrame();
            byte[] grande = jpeg(90, 4_000_000);
            try (ServidorCamara srv = iniciado(u, 300, 2000, 400);
                    Cliente c = new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\n\r\n", 4096)) {
                T.esperar("conectado", 2000, () -> srv.clientes() == 1);
                T.cierto(c.s.isConnected(), "cliente conectado");
                u.publicar(grande);
                u.publicar(grande);
                T.esperar("cortado por no leer", 4000, () -> srv.clientes() == 0);
                T.igual("HTTP/1.0 200 OK", get(srv.puerto(), "/")[0].split("\r\n")[0], "sigue atendiendo");
            }
            ServidorCamara srv = iniciado(u, 300, 2000, 60_000);
            try (Cliente c = new Cliente(srv.puerto(), "GET /video HTTP/1.0\r\n\r\n", 4096)) {
                T.esperar("conectado", 2000, () -> srv.clientes() == 1);
                T.cierto(c.s.isConnected(), "cliente conectado");
                u.publicar(grande);
                Thread.sleep(300);
                T.igual(1, srv.clientes(), "atascado escribiendo");
                long t = System.nanoTime();
                srv.close();
                T.cierto(System.nanoTime() - t < 1_000_000_000L, "close() volvió en seguida");
                T.esperar("el hilo atascado sale", 2000, () -> srv.clientes() == 0);
            } finally {
                srv.close();
            }
        });

        T.caso("close() corta un /video abierto, libera el puerto y es idempotente", () -> {
            UltimoFrame u = new UltimoFrame();
            ServidorCamara srv = iniciado(u);
            int p = srv.puerto();
            try (Cliente c = new Cliente(p, "GET /video HTTP/1.0\r\n\r\n")) {
                T.igual(CAB_VIDEO, c.cabecera(), "cabecera");
                u.publicar(jpeg(100, 5000));
                c.parte();
                srv.close();
                c.s.setSoTimeout(2000);
                try {
                    T.igual(-1, c.in.read(), "fin de flujo");
                } catch (SocketTimeoutException e) {
                    throw new AssertionError("close() no cortó el /video");
                } catch (IOException e) {
                    // RST: también cortó
                }
            }
            T.cierto(!srv.escuchando(), "ya no escucha");
            T.igual(-1, srv.puerto(), "puerto()");
            T.esperar("sin conexiones", 2000, () -> srv.clientes() == 0);
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), p), 1000);
                throw new AssertionError("aún acepta conexiones");
            } catch (ConnectException e) {
                // rechazada: nadie escucha
            }
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(p));
            }
            srv.close();
            try {
                srv.iniciar(0);
                throw new AssertionError("se reinició cerrado");
            } catch (IllegalStateException e) {
                // bien: se crea otro
            }
            try (ServidorCamara otro = new ServidorCamara(u)) {
                otro.iniciar(p);
                T.igual(p, otro.puerto(), "el mismo puerto otra vez");
                try {
                    otro.iniciar(0);
                    throw new AssertionError("iniciado dos veces");
                } catch (IllegalStateException e) {
                    // bien
                }
            }
        });

        T.caso("urls y direcciones locales", () -> {
            T.igual(8081, ServidorCamara.PUERTO_POR_OMISION, "puerto por omisión");
            T.igual(16, ServidorCamara.MAX_CLIENTES, "máximo de clientes");
            T.igual(Arrays.asList("http://192.168.1.20:8081/video", "http://10.0.0.5:8081/video"),
                    ServidorCamara.urls(Arrays.asList("192.168.1.20", "10.0.0.5"), 8081, "/video"), "dos");
            T.igual(Collections.singletonList("http://127.0.0.1:9000/shot.jpg"),
                    ServidorCamara.urls(Collections.<String>emptyList(), 9000, "/shot.jpg"), "sin direcciones");
            List<String> dirs = ServidorCamara.direccionesLocales();
            for (String d : dirs) {
                T.cierto(d.matches("\\d{1,3}(\\.\\d{1,3}){3}"), "IPv4: " + d);
                T.cierto(!d.startsWith("127.") && !d.startsWith("169.254."), "ni loopback ni enlace local: " + d);
            }
            List<String> us = ServidorCamara.urls(8081, "/video");
            T.igual(Math.max(1, dirs.size()), us.size(), "una por dirección");
            for (String url : us) T.cierto(url.matches("http://\\d{1,3}(\\.\\d{1,3}){3}:8081/video"), url);
        });
    }

    private static byte[] pedirCuerpo(int puerto, String pedido) throws IOException {
        byte[][] cuerpo = new byte[1][];
        String[] r = pedir(puerto, pedido, cuerpo);
        T.igual(cabJpeg(cuerpo[0].length), r[0], "cabecera");
        return cuerpo[0];
    }
}
