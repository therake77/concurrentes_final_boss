package vigia;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import vigia.nucleo.CanalArchivos;
import vigia.nucleo.CargadorFrames;
import vigia.nucleo.Claves;
import vigia.nucleo.Direccion;
import vigia.nucleo.ErrorRemoto;
import vigia.nucleo.Hashes;
import vigia.nucleo.Imagenes;

/** Almacén, caché de frames, direcciones, claves y cuentas de imágenes. */
final class PruebasUtiles {
    private PruebasUtiles() {}

    private static byte[] blob(int semilla, int n) {
        byte[] b = new byte[n];
        new java.util.Random(semilla).nextBytes(b);
        return b;
    }

    /** Cámara falsa de un solo pedido: guarda la primera línea recibida y responde {@code respuesta}. */
    private static java.net.ServerSocket camaraFalsa(byte[] respuesta, String[] linea) throws java.io.IOException {
        java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (java.net.Socket s = ss.accept()) {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                        s.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
                linea[0] = r.readLine();
                while (true) {
                    String l = r.readLine();
                    if (l == null || l.isEmpty()) break;
                }
                s.getOutputStream().write(respuesta);
            } catch (java.io.IOException e) {
                // la prueba lo nota
            }
        });
        t.setDaemon(true);
        t.start();
        return ss;
    }

    private static byte[] respuestaHttp(String estado, byte[] cuerpo) {
        byte[] cab = ("HTTP/1.0 " + estado + "\r\nContent-Type: image/jpeg\r\n\r\n")
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] r = java.util.Arrays.copyOf(cab, cab.length + cuerpo.length);
        System.arraycopy(cuerpo, 0, r, cab.length, cuerpo.length);
        return r;
    }

    static void correr() {
        T.caso("foto de alta desde una cámara: GET /shot.jpg aunque la URL sea /video", () -> {
            byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};
            String[] linea = new String[1];
            try (java.net.ServerSocket ss = camaraFalsa(respuestaHttp("200 OK", jpeg), linea)) {
                byte[] r = vigia.nucleo.FotoCamara.tomar("http://127.0.0.1:" + ss.getLocalPort() + "/video", 2000);
                T.igual(jpeg, r, "cuerpo");
                T.igual("GET /shot.jpg HTTP/1.0", linea[0], "pedido");
            }
        });

        T.caso("foto de alta desde una cámara: 503, cuerpo que no es JPEG y URL sin http://", () -> {
            String[] linea = new String[1];
            try (java.net.ServerSocket ss = camaraFalsa(respuestaHttp("503 Service Unavailable", new byte[] {'n'}),
                    linea)) {
                vigia.nucleo.FotoCamara.tomar("http://127.0.0.1:" + ss.getLocalPort(), 2000);
                throw new AssertionError("aceptó un 503");
            } catch (java.io.IOException e) {
                T.igual(true, e.getMessage().contains("503"), "menciona el 503: " + e.getMessage());
            }
            try (java.net.ServerSocket ss = camaraFalsa(respuestaHttp("200 OK", new byte[] {'h', 'o', 'l', 'a'}),
                    linea)) {
                vigia.nucleo.FotoCamara.tomar("http://127.0.0.1:" + ss.getLocalPort() + "/shot.jpg", 2000);
                throw new AssertionError("aceptó algo que no es JPEG");
            } catch (java.io.IOException e) {
                T.igual(true, e.getMessage().contains("JPEG"), "no es JPEG: " + e.getMessage());
            }
            try {
                vigia.nucleo.FotoCamara.tomar("rtsp://1.2.3.4/x", 2000);
                throw new AssertionError("aceptó rtsp://");
            } catch (java.io.IOException e) {
                T.igual(true, e.getMessage().contains("http://"), "solo http://");
            }
        });

        T.caso("FILE_PUT y FILE_GET, ERROR 10, SHA-256 comprobado y otra instancia si la actual cae", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(3, 0);
                    CanalArchivos c = new CanalArchivos(s.direcciones(), T.plazosCortos())) {
                byte[] datos = blob(1, 262_144);
                byte[] id = Hashes.sha256(datos);
                T.igual(3, c.subir(id, datos), "copias");
                T.igual(datos, c.bajar(id), "contenido");
                s.instancia(1).matar();
                T.igual(datos, c.bajar(id), "por otra instancia");
                try {
                    c.bajar(Hashes.sha256(new byte[] {1}));
                    throw new AssertionError("encontró un blob inexistente");
                } catch (ErrorRemoto e) {
                    T.igual(ErrorRemoto.BLOB_NO_ENCONTRADO, e.codigo, "código");
                }
                s.corromper = true;
                try {
                    c.bajar(id);
                    throw new AssertionError("aceptó datos alterados");
                } catch (java.io.IOException e) {
                    T.cierto(e.getMessage().contains("SHA-256"), e.getMessage());
                }
            }
        });

        T.caso("caché de frames: una descarga por frame, acotada en bytes, errores avisados", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(2, 0);
                    CargadorFrames f = new CargadorFrames(s.direcciones(), T.plazosCortos(), 2, 250_000, 100)) {
                List<byte[]> ids = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    byte[] d = blob(i, 100_000);
                    ids.add(Hashes.sha256(d));
                    s.blobs.put(Hashes.hex(Hashes.sha256(d)), d);
                }
                AtomicInteger llegaron = new AtomicInteger();
                // 20 filas del mismo frame: una sola descarga.
                for (int i = 0; i < 20; i++) {
                    f.pedir(ids.get(0), (d, e) -> {
                        if (d != null && d.length == 100_000) llegaron.incrementAndGet();
                    });
                }
                T.esperar("20 avisos", 3000, () -> llegaron.get() == 20);
                T.igual(1, s.instancia(1).descargas + s.instancia(2).descargas, "descargas");
                T.cierto(f.enCache(ids.get(0)) != null, "en caché");
                for (int i = 1; i < 5; i++) f.pedir(ids.get(i), (d, e) -> llegaron.incrementAndGet());
                T.esperar("las demás", 3000, () -> llegaron.get() == 24);
                T.cierto(f.bytesEnCache() <= 250_000, "caché de " + f.bytesEnCache());
                StringBuilder error = new StringBuilder();
                f.pedir(Hashes.sha256(new byte[] {7}), (d, e) -> {
                    synchronized (error) {
                        error.append(d == null ? e : "datos");
                    }
                });
                T.esperar("error", 3000, () -> {
                    synchronized (error) {
                        return error.length() > 0;
                    }
                });
                T.cierto(error.toString().contains("almacén"), error.toString());
            }
        });

        T.caso("caché de frames: la cola de descargas no crece sin límite", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(1, 0);
                    CargadorFrames f = new CargadorFrames(s.direcciones(), T.plazosCortos(), 1, 1_000_000, 8)) {
                s.instancia(1).callar();
                AtomicInteger descartados = new AtomicInteger();
                for (int i = 0; i < 200; i++) {
                    f.pedir(Hashes.sha256(blob(i, 16)), (d, e) -> {
                        if ("descartado".equals(e)) descartados.incrementAndGet();
                    });
                }
                T.cierto(f.pendientes() <= 8, "pendientes " + f.pendientes());
                T.cierto(descartados.get() >= 190, "descartados " + descartados.get());
            }
        });

        T.caso("direcciones: valores por defecto, formato del clúster y errores", () -> {
            List<Direccion> lab = Direccion.parsear(Direccion.RED_LABORATORIO);
            T.igual(4, lab.size(), "instancias");
            for (int i = 0; i < 4; i++) {
                Direccion d = lab.get(i);
                T.igual(i + 1, d.id, "id");
                T.igual("192.168.50.1" + (i + 1), d.host, "host");
                T.igual(7001 + i, d.puertoClientes, "clientes");
                T.igual(7201 + i, d.puertoArchivos, "archivos");
            }
            T.igual("10.0.2.2:7003", Direccion.parsear(Direccion.EMULADOR).get(2).toString(), "emulador");
            T.igual(7201, Direccion.parsear("  h:7001:7101:7201 \n\n").get(0).puertoArchivos, "4 campos");
            for (String mala : new String[] {"", "h:1", ":1:2", "h:x:2", "h:1:70000", "h h:1:2",
                String.join("\n", Collections.nCopies(9, "h:1:2"))}) {
                try {
                    Direccion.parsear(mala);
                    throw new AssertionError("aceptó «" + mala + "»");
                } catch (IllegalArgumentException esperado) {
                    // bien
                }
            }
        });

        T.caso("claves: origen, id de cliente y seq creciente", () -> {
            T.cierto(Claves.nuevoIdCliente().matches("and-[0-9a-f]{8}"), "formato");
            Claves c = new Claves("and-1a2b3c4d", 1733600000000L);
            T.igual("and-1a2b3c4d-1733600000000", c.origen, "origen");
            T.igual(1L, c.siguiente(), "desde 1");
            T.igual(2L, c.siguienteDeAlta(), "alta");
            T.igual(2L + Claves.RESERVA_ALTA, c.siguiente(), "tras la reserva");
        });

        T.caso("las 8 orientaciones EXIF", () -> {
            // Esquina en la que debe verse el primer píxel de la primera fila y el último de esa fila.
            String[][] esperado = {{"AI", "AD"}, {"AD", "AI"}, {"BD", "BI"}, {"BI", "BD"},
                {"AI", "BI"}, {"AD", "BD"}, {"BD", "AD"}, {"BI", "AI"}};
            for (int o = 1; o <= 8; o++) {
                T.igual(esperado[o - 1][0], esquina(o, 0, 0, 4, 3), "orientación " + o + ", primer píxel");
                T.igual(esperado[o - 1][1], esquina(o, 3, 0, 4, 3), "orientación " + o + ", fin de la fila");
            }
            T.igual(0, Imagenes.giro(0), "sin dato");
            T.cierto(!Imagenes.espejo(0), "sin dato");
        });

        T.caso("reducción a 640 px, compresión y recorte del rostro", () -> {
            T.igual("[640, 480]", java.util.Arrays.toString(Imagenes.reducir(4000, 3000, 640)), "4:3");
            T.igual("[480, 640]", java.util.Arrays.toString(Imagenes.reducir(3000, 4000, 640)), "vertical");
            T.igual("[320, 200]", java.util.Arrays.toString(Imagenes.reducir(320, 200, 640)), "no agranda");
            T.igual(4, Imagenes.muestreo(4000, 3000, 640), "muestreo");
            T.igual(1, Imagenes.muestreo(1000, 1000, 640), "sin muestreo");
            List<String> intentos = new ArrayList<>();
            byte[] r = Imagenes.comprimirHasta((calidad, escala) -> {
                intentos.add(calidad + "@" + escala);
                return new byte[(int) (calidad * 5000 * escala * escala)];
            }, Imagenes.MAX_BYTES);
            T.cierto(r.length <= 262_144, "tamaño " + r.length);
            T.igual("92@1.0", intentos.get(0), "empieza por la mejor calidad");
            T.igual("[88, 28, 144, 144]",
                    java.util.Arrays.toString(Imagenes.recorteRostro(640, 480, 100, 50, 120, 100)), "centrado");
            T.igual("[0, 0, 120, 120]",
                    java.util.Arrays.toString(Imagenes.recorteRostro(640, 480, 0, 0, 100, 100)), "pegado al borde");
            T.igual("[160, 0, 480, 480]",
                    java.util.Arrays.toString(Imagenes.recorteRostro(640, 480, 600, 400, 600, 600)), "enorme");
        });
    }

    /** Dónde queda el píxel (x, y) de una imagen ancho×alto tras reflejar y girar: A/B arriba/abajo, I/D. */
    private static String esquina(int orientacion, int x, int y, int ancho, int alto) {
        if (Imagenes.espejo(orientacion)) x = ancho - 1 - x;
        int w = ancho;
        int h = alto;
        for (int g = 0; g < Imagenes.giro(orientacion); g += 90) { // un cuarto de vuelta horario
            int nx = h - 1 - y;
            int ny = x;
            x = nx;
            y = ny;
            int t = w;
            w = h;
            h = t;
        }
        return (y == 0 ? "A" : "B") + (x == 0 ? "I" : "D");
    }
}
