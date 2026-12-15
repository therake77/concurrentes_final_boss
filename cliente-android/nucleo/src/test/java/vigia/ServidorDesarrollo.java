package vigia;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import javax.imageio.ImageIO;
import vigia.nucleo.Direccion;
import vigia.nucleo.Entradas;
import vigia.nucleo.Escritor;
import vigia.nucleo.Hashes;
import vigia.nucleo.Lector;
import vigia.nucleo.Tipos;
import vigia.nucleo.Trama;

/**
 * Clúster de desarrollo en memoria (como el {@code DevNode} de Dog): K instancias que comparten un log y un almacén,
 * con «consenso» instantáneo. Habla el puerto de clientes y el de archivos, emite detecciones con frames y hace el
 * {@code ENROLL} (con los errores que {@code MainServer} da en el alta). Permite matar, enmudecer o atascar una instancia. <b>No es
 * {@code MainServer}</b>: solo aplica las reglas que el cliente necesita ver.
 *
 * <p><b>Hilos:</b> dos aceptadores por instancia; un lector y un escritor por conexión. <b>Candado:</b> el monitor del
 * servidor protege el log, el catálogo, los blobs y el reparto de {@code EVENT}.
 *
 * <p>Suelto: {@code ./build.sh servidor [base]} abre las instancias en {@code 127.0.0.1:base+1..base+4} (archivos en
 * {@code base+201..}) y acepta órdenes por la entrada estándar (ver {@link #main}).
 */
public final class ServidorDesarrollo implements AutoCloseable {
    private static final byte[] LAPIDA = new Entradas.Sobre(0, "", 0, new byte[0]).codificar();

    private final List<byte[]> vista = new ArrayList<>();
    private final LinkedHashMap<Integer, String> personas = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, String[]> camaras = new LinkedHashMap<>(); // id -> {nombre, url}
    final Map<String, byte[]> blobs = new ConcurrentHashMap<>();
    private final Map<String, long[]> idempotencia = new HashMap<>(); // origen#seq -> {índice, código, personaId}
    private long seqPropio;

    /** Entradas tal como llegaron por {@code SUBMIT}, para comprobar los reintentos. */
    final List<byte[]> submits = new ArrayList<>();
    /** Cargas de {@code ENROLL} sin el reqId. */
    final List<byte[]> altas = new ArrayList<>();

    volatile String corrida = "dev1";
    volatile int lider = 1;
    volatile int maxBrecha = 10_000;
    volatile int maxPagina = 100_000;
    volatile boolean sinQuorum;
    volatile boolean sinIa;
    /** Las próximas N escrituras se aplican y se corta la conexión sin responder. */
    volatile int cortes;
    volatile boolean corromper;

    final List<Instancia> instancias = new ArrayList<>();

    /** @param base 0 para puertos libres; si no, clientes en base+id y archivos en base+200+id */
    ServidorDesarrollo(int n, int base) throws IOException {
        for (int id = 1; id <= n; id++) {
            Instancia i = new Instancia(id, base == 0 ? 0 : base + id, base == 0 ? 0 : base + 200 + id);
            instancias.add(i);
            i.abrir();
        }
    }

    List<Direccion> direcciones() {
        List<Direccion> r = new ArrayList<>();
        for (Instancia i : instancias) r.add(new Direccion(i.id, "127.0.0.1", i.puertoClientes, i.puertoArchivos));
        return r;
    }

    Instancia instancia(int id) {
        return instancias.get(id - 1);
    }

    synchronized long ultimo() {
        return vista.size();
    }

    synchronized byte[] entrada(long indice) {
        return vista.get((int) indice - 1);
    }

    synchronized Map<Integer, String> personas() {
        return new LinkedHashMap<>(personas);
    }

    // ------------------------------------------------------------------ escritura del log

    /** Agrega una entrada (o su lápida si {@code ok} es falso) y la reparte a los suscritos. */
    private synchronized long agregar(byte[] entrada, boolean ok) {
        vista.add(ok ? entrada : LAPIDA);
        long indice = vista.size();
        for (Instancia i : instancias) i.repartir(indice, vista.get((int) indice - 1));
        return indice;
    }

    private synchronized byte[] sobre(int tipo, byte[] cuerpo) {
        return new Entradas.Sobre(tipo, "ms1-1733600000000", ++seqPropio, cuerpo).codificar();
    }

    synchronized long camara(int id, String nombre) {
        String url = "http://192.168.50." + (20 + id) + ":8081/video";
        camaras.put(id, new String[] {nombre, url});
        return agregar(sobre(Entradas.CAMERA_ADD, new Escritor().u16(id).str(url).str(nombre).aBytes()), true);
    }

    synchronized long quitarCamara(int id) {
        camaras.remove(id);
        return agregar(sobre(Entradas.CAMERA_REMOVE, new Escritor().u16(id).aBytes()), true);
    }

    synchronized long persona(String nombre) {
        return agregar(sobre(Entradas.PERSON_ADD, cuerpoPersona(nombre, new ArrayList<>())), true);
    }

    private byte[] cuerpoPersona(String nombre, List<byte[]> fotos) {
        personas.put(personas.size() + 1, nombre);
        Escritor e = new Escritor().str(nombre).u16(Math.max(3, fotos.size()));
        for (int i = 0; i < Math.max(3, fotos.size()); i++) {
            byte[] foto = i < fotos.size() ? fotos.get(i) : Hashes.sha256(new byte[] {(byte) i});
            e.bytes(foto).bytes(Hashes.sha256(foto));
        }
        e.u32(1).u32(128).f32(1f);
        for (int i = 1; i < 128; i++) e.f32(0f);
        return e.aBytes();
    }

    synchronized long manual(String texto) {
        return agregar(sobre(Entradas.MANUAL_ENTRY, new Escritor().str(texto).aBytes()), true);
    }

    synchronized long lapida() {
        return agregar(LAPIDA, false);
    }

    /** Genera el frame, lo guarda en el almacén y confirma la {@code DETECTION}. */
    long detectar(int camara, long horaMs, Entradas.Caja... cajas) {
        byte[] jpeg = frame(camara, horaMs, cajas);
        byte[] sha = Hashes.sha256(jpeg);
        blobs.put(Hashes.hex(sha), jpeg);
        Entradas.Deteccion d = new Entradas.Deteccion(1, camara, horaMs, 1, sha, cajas);
        synchronized (this) {
            return agregar(sobre(Entradas.DETECTION, d.cuerpo()), true);
        }
    }

    /** Frame de 640×480 con una cara dibujada dentro de cada caja. */
    static byte[] frame(int camara, long horaMs, Entradas.Caja... cajas) {
        System.setProperty("java.awt.headless", "true");
        BufferedImage img = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(camara % 2 == 0 ? new Color(70, 100, 80) : new Color(80, 90, 120));
        g.fillRect(0, 0, 640, 480);
        g.setColor(new Color(255, 255, 255, 60));
        for (int x = 0; x < 640; x += 80) g.drawLine(x, 0, x, 480);
        for (int y = 0; y < 480; y += 80) g.drawLine(0, y, 640, y);
        Color[] pieles = {new Color(150, 150, 150), new Color(230, 185, 140), new Color(190, 130, 90),
            new Color(245, 210, 180)};
        for (Entradas.Caja c : cajas) {
            g.setColor(pieles[c.persona % pieles.length]);
            g.fillOval(c.x, c.y, c.ancho, c.alto);
            g.setColor(Color.BLACK);
            g.fillOval(c.x + c.ancho / 4, c.y + c.alto / 3, c.ancho / 8 + 1, c.alto / 10 + 1);
            g.fillOval(c.x + 5 * c.ancho / 8, c.y + c.alto / 3, c.ancho / 8 + 1, c.alto / 10 + 1);
            g.drawArc(c.x + c.ancho / 4, c.y + c.alto / 2, c.ancho / 2, c.alto / 4, 200, 140);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            g.setColor(Color.WHITE);
            g.drawString("p" + c.persona, c.x, c.y + c.alto + 14);
        }
        g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 22));
        g.setColor(Color.WHITE);
        g.drawString("CAM " + camara + "  " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS"))
                + "  #" + (horaMs % 100000), 12, 28);
        g.dispose();
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            ImageIO.write(img, "jpg", b);
            return b.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ instancias y conexiones

    final class Instancia {
        final int id;
        int puertoClientes, puertoArchivos;
        private ServerSocket clientes, archivos;
        private final Set<Cliente> conexiones = ConcurrentHashMap.newKeySet();
        private volatile boolean muda;
        /** Índice en el que se quedó, o -1 si está al día. */
        private volatile long atascada = -1;
        volatile int conexionesAceptadas;
        volatile int descargas;

        Instancia(int id, int pc, int pa) {
            this.id = id;
            this.puertoClientes = pc;
            this.puertoArchivos = pa;
        }

        synchronized void abrir() throws IOException {
            clientes = escuchar(puertoClientes);
            archivos = escuchar(puertoArchivos);
            puertoClientes = clientes.getLocalPort();
            puertoArchivos = archivos.getLocalPort();
            aceptar(clientes, false);
            aceptar(archivos, true);
        }

        /** Justo después de {@link #matar()} el sistema puede tardar en soltar el puerto: reintenta un momento. */
        private ServerSocket escuchar(int puerto) throws IOException {
            for (int intento = 0; ; intento++) {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                try {
                    s.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), puerto), 50);
                    return s;
                } catch (java.net.BindException e) {
                    s.close();
                    if (intento == 100) throw e;
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException x) {
                        throw e;
                    }
                }
            }
        }

        private void aceptar(ServerSocket s, boolean deArchivos) {
            Thread t = new Thread(() -> {
                while (!s.isClosed()) {
                    try {
                        Cliente c = new Cliente(this, s.accept());
                        conexiones.add(c);
                        if (!deArchivos) conexionesAceptadas++;
                        c.arrancar(deArchivos);
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "dev-acepta-" + id);
            t.setDaemon(true);
            t.start();
        }

        /** Como matar el proceso: se cierran los puertos y las conexiones. */
        synchronized void matar() {
            cerrar(clientes);
            cerrar(archivos);
            for (Cliente c : conexiones) c.cerrar();
            conexiones.clear();
        }

        void revivir() throws IOException {
            muda = false;
            atascada = -1;
            abrir();
        }

        /** Calla sin cerrar ningún socket (proceso colgado o cable desconectado). */
        void callar() {
            muda = true;
        }

        /** Contesta, pero deja de recibir lo que confirma el resto (aislada del consenso). */
        void atascar() {
            synchronized (ServidorDesarrollo.this) {
                atascada = vista.size();
            }
        }

        private void repartir(long indice, byte[] entrada) {
            if (muda || atascada >= 0) return;
            byte[] evento = new Escritor().u64(indice).bytes(entrada).aBytes();
            for (Cliente c : conexiones) {
                if (c.desde >= 0 && indice > c.desde) c.enviar(Tipos.EVENT, evento);
            }
        }

        private long indiceVisible() {
            return atascada >= 0 ? atascada : ultimo();
        }
    }

    private static void cerrar(ServerSocket s) {
        try {
            if (s != null) s.close();
        } catch (IOException ignorado) {
            // ya cerrado
        }
    }

    final class Cliente {
        private final Instancia nodo;
        private final Socket socket;
        private final LinkedBlockingQueue<byte[]> cola = new LinkedBlockingQueue<>();
        private Thread escritor;
        private volatile long desde = -1;

        Cliente(Instancia nodo, Socket socket) {
            this.nodo = nodo;
            this.socket = socket;
        }

        void enviar(int tipo, byte[] carga) {
            if (!nodo.muda) cola.add(Trama.codificar(tipo, carga));
        }

        void cerrar() {
            try {
                socket.close();
            } catch (IOException ignorado) {
                // ya cerrado
            }
            if (escritor != null) escritor.interrupt();
        }

        void arrancar(boolean deArchivos) throws IOException {
            OutputStream out = socket.getOutputStream();
            escritor = new Thread(() -> {
                try {
                    while (true) {
                        out.write(cola.take());
                        out.flush();
                    }
                } catch (IOException | InterruptedException e) {
                    // conexión cerrada
                }
            }, "dev-escritor");
            escritor.setDaemon(true);
            escritor.start();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            Thread lector = new Thread(() -> {
                try {
                    while (true) {
                        Trama t = Trama.leer(in);
                        if (nodo.muda) continue;
                        if (t.tipo == Tipos.PING) enviar(Tipos.PONG, t.carga);
                        else if (deArchivos) archivos(t);
                        else atender(t);
                    }
                } catch (IOException e) {
                    // el cliente cerró
                } finally {
                    cerrar();
                    nodo.conexiones.remove(this);
                }
            }, "dev-lector");
            lector.setDaemon(true);
            lector.start();
        }

        private void error(int codigo, long reqId, String mensaje) {
            enviar(Tipos.ERROR, new Escritor().u16(codigo).u64(reqId).str(mensaje).aBytes());
        }

        private void atender(Trama t) throws IOException {
            Lector l = new Lector(t.carga);
            switch (t.tipo) {
                case Tipos.STATE_REQ: {
                    enviar(Tipos.STATE_RESP, new Escritor().u8(nodo.id).str("java").u8(2).str(corrida).u8(1).aBytes());
                    break;
                }
                case Tipos.CLIENT_HELLO: {
                    long reqId = l.u64();
                    Escritor e = new Escritor().u64(reqId).u8(nodo.id).u8(lider).u64(nodo.indiceVisible())
                            .u16(instancias.size());
                    for (Instancia i : instancias) {
                        e.u8(i.id).str("127.0.0.1").u16(i.puertoClientes).u16(i.puertoArchivos);
                    }
                    enviar(Tipos.CLIENT_WELCOME, e.aBytes());
                    break;
                }
                case Tipos.CATALOG_REQ: {
                    long reqId = l.u64();
                    synchronized (ServidorDesarrollo.this) {
                        Escritor e = new Escritor().u64(reqId).u64(nodo.indiceVisible()).u32(1).u32(1)
                                .u16(personas.size());
                        for (Map.Entry<Integer, String> p : personas.entrySet()) e.u32(p.getKey()).str(p.getValue());
                        e.u16(camaras.size());
                        for (Map.Entry<Integer, String[]> k : camaras.entrySet()) {
                            e.u16(k.getKey()).str(k.getValue()[0]).str(k.getValue()[1]);
                        }
                        enviar(Tipos.CATALOG, e.aBytes());
                    }
                    break;
                }
                case Tipos.HISTORY_REQ: {
                    long reqId = l.u64();
                    long despues = l.u64();
                    long limite = Math.min(l.u32(), maxPagina);
                    synchronized (ServidorDesarrollo.this) {
                        long ultimo = nodo.indiceVisible();
                        Escritor items = new Escritor();
                        int n = 0;
                        long i = despues;
                        long bytes = 13;
                        while (i < ultimo && n < limite) {
                            byte[] v = vista.get((int) i);
                            if (n > 0 && bytes + 12 + v.length > Trama.MAX_CARGA) break;
                            items.u64(i + 1).bytes(v);
                            bytes += 12 + v.length;
                            n++;
                            i++;
                        }
                        enviar(Tipos.HISTORY_RESP, new Escritor().u64(reqId).u8(i < ultimo ? 1 : 0).u32(n)
                                .crudo(items.aBytes()).aBytes());
                    }
                    break;
                }
                case Tipos.SUBSCRIBE: {
                    long reqId = l.u64();
                    long pedido = l.u64();
                    synchronized (ServidorDesarrollo.this) {
                        long ultimo = nodo.indiceVisible();
                        if (ultimo - pedido > maxBrecha) {
                            error(13, reqId, "brecha demasiado grande");
                            break;
                        }
                        enviar(Tipos.SUBSCRIBE_OK, new Escritor().u64(reqId).u64(ultimo).aBytes());
                        for (long i = pedido + 1; i <= ultimo; i++) {
                            enviar(Tipos.EVENT, new Escritor().u64(i).bytes(vista.get((int) i - 1)).aBytes());
                        }
                        desde = Math.max(pedido, ultimo);
                    }
                    break;
                }
                case Tipos.SUBMIT:
                    submit(l);
                    break;
                case Tipos.ENROLL:
                    alta(l);
                    break;
                default:
                    break;
            }
        }

        private boolean redirigido(long reqId) {
            if (sinQuorum) {
                error(5, reqId, "sin quórum");
                return true;
            }
            if (nodo.id != lider) {
                Instancia i = instancia(lider);
                enviar(Tipos.REDIRECT, new Escritor().u8(i.id).str("127.0.0.1").u16(i.puertoClientes).aBytes());
                return true;
            }
            return false;
        }

        private void submit(Lector l) throws IOException {
            long reqId = l.u64();
            byte[] entrada = l.bytes();
            if (redirigido(reqId)) return;
            Entradas.Sobre s = Entradas.sobre(entrada);
            long[] r;
            synchronized (ServidorDesarrollo.this) {
                submits.add(entrada);
                r = idempotencia.get(s.origen + "#" + s.seq);
                if (r == null) {
                    int codigo = 0;
                    if (s.tipo == Entradas.MANUAL_ENTRY) {
                        int n = Entradas.bytesUtf8(Entradas.textoManual(s.cuerpo));
                        if (n < 1 || n > 500) codigo = 31;
                    }
                    r = new long[] {agregar(entrada, codigo == 0), codigo, 0};
                    idempotencia.put(s.origen + "#" + s.seq, r);
                }
            }
            if (cortes > 0) {
                cortes--;
                cerrar();
                return;
            }
            if (r[1] == 0) enviar(Tipos.SUBMIT_OK, new Escritor().u64(reqId).u64(r[0]).aBytes());
            else error((int) r[1], reqId, "rechazada");
        }

        /** Simula el alta: según el nombre, devuelve cada error de interfaces.md §2.5. */
        private void alta(Lector l) throws IOException {
            long reqId = l.u64();
            byte[] resto = l.crudo(l.restante());
            if (redirigido(reqId)) return;
            Lector r = new Lector(resto);
            String origen = r.str();
            long seq = r.u64();
            String nombre = r.str();
            int n = r.u16();
            List<byte[]> fotos = new ArrayList<>();
            for (int i = 0; i < n; i++) fotos.add(r.sha());
            r.fin();
            long[] hecho;
            synchronized (ServidorDesarrollo.this) {
                altas.add(resto);
                hecho = idempotencia.get(origen + "#" + seq);
            }
            if (hecho == null) {
                for (byte[] f : fotos) {
                    if (!blobs.containsKey(Hashes.hex(f)) || nombre.contains("ilegible")) {
                        error(22, reqId, "la foto 1 no está en el almacén");
                        return;
                    }
                }
                if (nombre.contains("sinrostro")) {
                    error(20, reqId, "la foto 2 no tiene rostro");
                    return;
                }
                if (nombre.contains("dosrostros")) {
                    error(21, reqId, "la foto 3 tiene más de un rostro");
                    return;
                }
                // Los textos son los de Altas.java de MainServer: el cliente los distingue por ellos.
                if (nombre.contains("sindetector")) {
                    error(99, reqId, "no hay modelo de detector activo");
                    return;
                }
                if (nombre.contains("detectorroto")) {
                    error(99, reqId, "detector no disponible: no se pudo cargar libdetector");
                    return;
                }
                if (nombre.contains("sinembeddings")) {
                    error(34, reqId, "no hay modelo de embeddings activo");
                    return;
                }
                if (sinIa || nombre.contains("sinia")) {
                    error(23, reqId, "subsistema de IA no disponible");
                    return;
                }
                synchronized (ServidorDesarrollo.this) {
                    byte[] cuerpo = cuerpoPersona(nombre, fotos);
                    long indice = agregar(new Entradas.Sobre(Entradas.PERSON_ADD, origen, seq, cuerpo).codificar(), true);
                    hecho = new long[] {indice, 0, personas.size()};
                    idempotencia.put(origen + "#" + seq, hecho);
                }
            }
            if (cortes > 0) {
                cortes--;
                cerrar();
                return;
            }
            enviar(Tipos.ENROLL_OK, new Escritor().u64(reqId).u64(hecho[0]).u32(hecho[2]).aBytes());
        }

        private void archivos(Trama t) throws IOException {
            Lector l = new Lector(t.carga);
            long reqId = l.u64();
            byte[] sha = l.sha();
            if (t.tipo == Tipos.FILE_PUT) {
                byte[] datos = l.bytes();
                if (datos.length > 262_144 || !java.util.Arrays.equals(Hashes.sha256(datos), sha)) {
                    error(1, reqId, "petición mal formada");
                    return;
                }
                blobs.put(Hashes.hex(sha), datos);
                enviar(Tipos.FILE_PUT_OK, new Escritor().u64(reqId).u8(3).aBytes());
            } else if (t.tipo == Tipos.FILE_GET) {
                nodo.descargas++;
                byte[] datos = blobs.get(Hashes.hex(sha));
                if (datos == null) {
                    error(10, reqId, "blob no encontrado");
                    return;
                }
                if (corromper) {
                    datos = datos.clone();
                    datos[0] ^= 1;
                }
                enviar(Tipos.FILE_DATA, new Escritor().u64(reqId).bytes(sha).bytes(datos).aBytes());
            }
        }
    }

    @Override
    public void close() {
        for (Instancia i : instancias) i.matar();
    }

    // ------------------------------------------------------------------ uso suelto

    /**
     * Órdenes por la entrada estándar: {@code matar N}, {@code revivir N}, {@code callar N}, {@code atascar N},
     * {@code lider N}, {@code rafaga K}, {@code detectar K}, {@code pausa}, {@code sigue}, {@code estado},
     * {@code salir}.
     */
    public static void main(String[] args) throws Exception {
        int base = args.length > 0 ? Integer.parseInt(args[0]) : 17000;
        ServidorDesarrollo s = new ServidorDesarrollo(4, base);
        // Cada arranque es un log nuevo, así que es otra corrida: los clientes recargan su tabla.
        s.corrida = "desarrollo-" + System.currentTimeMillis() % 100000;
        s.camara(1, "Puerta");
        s.camara(2, "Patio");
        s.persona("Ana");
        s.persona("Beto");
        s.manual("arranque del servidor de desarrollo");
        Random azar = new Random(7);
        for (int i = 0; i < 6; i++) s.alAzar(azar);
        boolean[] pausa = {false};
        Thread emisor = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException e) {
                    return;
                }
                if (!pausa[0]) s.alAzar(azar);
            }
        }, "dev-emisor");
        emisor.setDaemon(true);
        emisor.start();
        System.out.println("servidor de desarrollo: clientes " + (base + 1) + "-" + (base + 4) + ", archivos "
                + (base + 201) + "-" + (base + 204) + " en 127.0.0.1");
        BufferedReader en = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String linea;
        while ((linea = en.readLine()) != null) {
            String[] p = linea.trim().split("\\s+");
            int n = p.length > 1 ? Integer.parseInt(p[1]) : 0;
            switch (p[0]) {
                case "matar": s.instancia(n).matar(); break;
                case "revivir": s.instancia(n).matar(); s.instancia(n).revivir(); break;
                case "callar": s.instancia(n).callar(); break;
                case "atascar": s.instancia(n).atascar(); break;
                case "lider": s.lider = n; break;
                case "rafaga": for (int i = 0; i < n; i++) s.alAzar(azar); break;
                case "detectar": for (int i = 0; i < n; i++) s.alAzar(azar); break;
                case "pausa": pausa[0] = true; break;
                case "sigue": pausa[0] = false; break;
                case "estado": break;
                case "salir": s.close(); return;
                default: System.out.println("orden desconocida");
            }
            StringBuilder b = new StringBuilder("ok " + linea + " | índice " + s.ultimo() + " | personas "
                    + s.personas().values() + " | conexiones");
            for (Instancia i : s.instancias) b.append(' ').append(i.id).append(':').append(i.conexiones.size());
            System.out.println(b);
        }
        Thread.currentThread().join(); // sin entrada estándar, sigue sirviendo
    }

    /** Una detección de 1 a 3 caras en una de las dos cámaras. */
    void alAzar(Random azar) {
        int camara = 1 + azar.nextInt(2);
        int caras = 1 + (azar.nextInt(4) == 0 ? 1 + azar.nextInt(2) : 0);
        Entradas.Caja[] cajas = new Entradas.Caja[caras];
        int conocidas = personas().size();
        for (int i = 0; i < caras; i++) {
            int lado = 80 + azar.nextInt(80);
            int persona = azar.nextInt(conocidas + 1);
            cajas[i] = new Entradas.Caja(20 + i * 200 + azar.nextInt(30), 60 + azar.nextInt(220), lado,
                    lado + 10, persona, persona == 0 ? 0.2f : 0.6f + azar.nextInt(35) / 100f);
        }
        detectar(camara, System.currentTimeMillis(), cajas);
    }
}
