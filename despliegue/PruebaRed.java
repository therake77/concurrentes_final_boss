import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;

/**
 * Prueba de red de las PCs del sistema. Un solo archivo, sin compilar y sin bibliotecas:
 *
 * <pre>
 *   java despliegue/PruebaRed.java escuchar [--config archivo] [--id n]
 *   java despliegue/PruebaRed.java probar   [--config archivo] [--id n]
 * </pre>
 *
 * {@code escuchar} abre los 3 puertos del id (clientes, consenso y archivos) y, si esta PC corre un AIController
 * según {@code ai.controller.<n>}, sus 3 puertos (MainServer, workers y otro controller), y responde PONG a cada PING.
 * {@code probar} conecta a esos puertos de las demás PCs, envía un PING y muestra el resultado y el tiempo de ida y
 * vuelta. Sin {@code --config} usa {@code config/lan/cluster.properties}; sin {@code --id} lo deduce como
 * {@code arrancar.sh}: el {@code node.<id>} cuya IP es de esta máquina (si no hay uno solo, pide {@code --id}).
 *
 * <p>Habla las tramas del protocolo (docs/interfaces.md §1): {@code u32 largo | u8 tipo | carga}; PING = 0x02,
 * PONG = 0x03. Los puertos de workers y de pares del AIController son el de MainServer + 1 y + 2
 * (arquitectura.md §10: 7601, 7602, 7603). Con los hosts marcador de la tabla de IPs pendiente se niega a seguir.
 *
 * <p>Hilos: uno por puerto que escucha (acepta conexiones) y uno por conexión aceptada (demonio); no comparten estado.
 */
public final class PruebaRed {
    private static final int PING = 0x02;
    private static final int PONG = 0x03;
    private static final String[] PUERTOS_NODO = {"clientes", "consenso", "archivos"};
    private static final String[] PUERTOS_IA = {"MainServer", "workers", "otro controller"};

    /** Un proceso con tres puertos: un MainServer o un AIController. */
    private static final class Destino {
        final String nombre;
        final String host;
        final String[] etiquetas;
        final int[] puertos;

        Destino(String nombre, String host, String[] etiquetas, int[] puertos) {
            this.nombre = nombre;
            this.host = host;
            this.etiquetas = etiquetas;
            this.puertos = puertos;
        }
    }

    private static final class Config {
        final Map<Integer, Destino> nodos = new TreeMap<>();
        final Map<Integer, Destino> controllers = new TreeMap<>();
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || (!args[0].equals("escuchar") && !args[0].equals("probar"))) {
            System.err.println("uso: java despliegue/PruebaRed.java escuchar|probar [--config archivo] [--id n]");
            System.exit(2);
        }
        String orden = args[0];
        Path archivo = Paths.get("config", "lan", "cluster.properties");
        Integer id = null;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--config") && i + 1 < args.length) archivo = Paths.get(args[++i]);
            else if (args[i].equals("--id") && i + 1 < args.length) id = Integer.parseInt(args[++i]);
            else {
                System.err.println("argumento desconocido: " + args[i]);
                System.exit(2);
            }
        }
        Config config = leer(archivo);
        if (id == null) id = deducirId(config.nodos);
        if (!config.nodos.containsKey(id)) fallar("el id " + id + " no está en " + archivo);
        Destino yo = config.nodos.get(id);
        System.out.println("configuración: " + archivo + "; este nodo es el " + id + " (" + yo.host + ")");
        if (orden.equals("escuchar")) escuchar(yo, config);
        else System.exit(probar(config, id) ? 0 : 1);
    }

    private static void fallar(String motivo) {
        System.err.println(motivo);
        System.exit(1);
    }

    // ---------------------------------------------------------------- configuración

    /** Los hosts de una tabla de IPs pendiente son marcadores (192.168.X.PC1): no se prueba contra ellos. */
    private static boolean esMarcador(String host) {
        return host.contains(".X.") || host.matches(".*PC[0-9].*");
    }

    private static Config leer(Path archivo) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(archivo, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            fallar("no se pudo leer " + archivo + ": " + e.getMessage() + " (¿se corrió desde la raíz del repo?)");
        }
        Config c = new Config();
        for (String k : p.stringPropertyNames()) {
            String[] partes = p.getProperty(k).trim().split(":");
            if (k.startsWith("node.")) {
                if (partes.length != 4) fallar(k + " debe ser host:puertoClientes:puertoConsenso:puertoArchivos");
                int id = Integer.parseInt(k.substring(5));
                c.nodos.put(id, new Destino("MainServer " + id, partes[0], PUERTOS_NODO, new int[] {
                    Integer.parseInt(partes[1]), Integer.parseInt(partes[2]), Integer.parseInt(partes[3])}));
            } else if (k.startsWith("ai.controller.")) {
                if (partes.length != 2) fallar(k + " debe ser host:puerto");
                int n = Integer.parseInt(k.substring("ai.controller.".length()));
                int base = Integer.parseInt(partes[1]);
                c.controllers.put(n, new Destino("AIController " + n, partes[0], PUERTOS_IA,
                        new int[] {base, base + 1, base + 2}));
            }
        }
        if (c.nodos.isEmpty()) fallar("no hay nodos en " + archivo);
        for (Destino d : c.nodos.values()) sinMarcador(d, archivo);
        for (Destino d : c.controllers.values()) sinMarcador(d, archivo);
        return c;
    }

    private static void sinMarcador(Destino d, Path archivo) {
        if (esMarcador(d.host)) {
            fallar(d.nombre + " tiene el host " + d.host + " en " + archivo
                    + ": es un marcador, la tabla de IPs está pendiente. Escribir las IPs reales.");
        }
    }

    /** Las direcciones IPv4 de esta máquina (incluida 127.0.0.1). */
    private static Set<String> direccionesLocales() {
        Set<String> r = new HashSet<>();
        try {
            for (Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces(); e.hasMoreElements();) {
                NetworkInterface ni = e.nextElement();
                for (Enumeration<InetAddress> a = ni.getInetAddresses(); a.hasMoreElements();) {
                    InetAddress ia = a.nextElement();
                    if (ia.getAddress().length == 4) r.add(ia.getHostAddress());
                }
            }
        } catch (IOException e) {
            // nada: la lista queda con lo que se pudo leer
        }
        return r;
    }

    private static boolean esLocal(Destino d, Set<String> locales) {
        try {
            return locales.contains(InetAddress.getByName(d.host).getHostAddress());
        } catch (IOException e) {
            return false; // host que no resuelve: no es de esta máquina
        }
    }

    /** El único {@code node.<id>} cuya IP es de esta máquina; si no hay uno solo, pide {@code --id}. */
    private static int deducirId(Map<Integer, Destino> nodos) {
        Set<String> locales = direccionesLocales();
        List<Integer> candidatos = new ArrayList<>();
        for (Map.Entry<Integer, Destino> n : nodos.entrySet()) {
            if (esLocal(n.getValue(), locales)) candidatos.add(n.getKey());
        }
        if (candidatos.size() != 1) {
            fallar(candidatos.isEmpty()
                    ? "ningún node.<id> tiene una IP de esta máquina (" + String.join(", ", new java.util.TreeSet<>(locales))
                            + "): usar --id"
                    : "varios nodos (" + candidatos + ") tienen una IP de esta máquina: usar --id");
        }
        return candidatos.get(0);
    }

    // ---------------------------------------------------------------- escuchar

    private static void escuchar(Destino yo, Config config) throws Exception {
        abrirPuertos(yo);
        Set<String> locales = direccionesLocales();
        for (Destino c : config.controllers.values()) {
            if (esLocal(c, locales)) abrirPuertos(c);
        }
        System.out.println("responde PONG a cada PING. Ctrl+C para salir.");
    }

    private static void abrirPuertos(Destino d) {
        for (int i = 0; i < 3; i++) {
            final int puerto = d.puertos[i];
            final String nombre = d.nombre + ", " + d.etiquetas[i];
            ServerSocket ss;
            try {
                ss = new ServerSocket(puerto, 50); // en todas las interfaces, para ver también el firewall
            } catch (IOException e) {
                fallar("no se pudo escuchar en el puerto " + puerto + " (" + nombre + "): " + e.getMessage());
                return;
            }
            new Thread(() -> aceptar(ss, nombre, puerto), "escucha " + puerto).start();
            System.out.println("escuchando en el puerto " + puerto + " (" + nombre + ")");
        }
    }

    private static void aceptar(ServerSocket ss, String nombre, int puerto) {
        for (;;) {
            try {
                Socket s = ss.accept();
                System.out.println("conexión de " + s.getRemoteSocketAddress() + " al puerto " + puerto + " (" + nombre + ")");
                Thread t = new Thread(() -> atender(s), "conexión");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private static void atender(Socket s) {
        try (Socket socket = s) {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            for (;;) {
                int largo = in.readInt();
                if (largo < 1 || largo > (1 << 20) + 1) return;
                int tipo = in.readUnsignedByte();
                byte[] carga = new byte[largo - 1];
                in.readFully(carga);
                if (tipo == PING) {
                    out.writeInt(carga.length + 1);
                    out.writeByte(PONG);
                    out.write(carga);
                    out.flush();
                }
            }
        } catch (IOException e) {
            // el otro lado cerró
        }
    }

    // ---------------------------------------------------------------- probar

    private static boolean probar(Config config, int yo) {
        System.out.printf("%-16s %-18s %-8s %-16s %s%n", "proceso", "host", "puerto", "tipo", "resultado");
        Set<String> locales = direccionesLocales();
        boolean todoBien = true;
        for (Map.Entry<Integer, Destino> n : config.nodos.entrySet()) {
            if (n.getKey() != yo) todoBien &= probarDestino(n.getValue());
        }
        for (Destino c : config.controllers.values()) {
            if (!esLocal(c, locales)) todoBien &= probarDestino(c);
        }
        System.out.println(todoBien ? "todos los puertos responden" : "hay puertos que no responden");
        return todoBien;
    }

    private static boolean probarDestino(Destino d) {
        boolean bien = true;
        for (int i = 0; i < 3; i++) {
            String resultado;
            try {
                long ms = ping(d.host, d.puertos[i]);
                resultado = String.format("OK  %d ms", ms);
            } catch (IOException e) {
                bien = false;
                resultado = "FALLA  " + e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            System.out.printf("%-16s %-18s %-8d %-16s %s%n", d.nombre, d.host, d.puertos[i], d.etiquetas[i], resultado);
        }
        return bien;
    }

    /** Conecta, envía un PING con 8 bytes y espera el PONG igual; devuelve el tiempo de ida y vuelta en ms. */
    private static long ping(String host, int puerto) throws IOException {
        long inicio = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, puerto), 2000);
            s.setSoTimeout(2000);
            s.setTcpNoDelay(true);
            byte[] datos = java.nio.ByteBuffer.allocate(8).putLong(inicio).array();
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            out.writeInt(datos.length + 1);
            out.writeByte(PING);
            out.write(datos);
            out.flush();
            DataInputStream in = new DataInputStream(s.getInputStream());
            int largo = in.readInt();
            int tipo = in.readUnsignedByte();
            byte[] carga = new byte[largo - 1];
            in.readFully(carga);
            if (tipo != PONG || !java.util.Arrays.equals(datos, carga)) {
                throw new IOException("respuesta inesperada (tipo 0x" + Integer.toHexString(tipo) + ")");
            }
        }
        return (System.nanoTime() - inicio) / 1_000_000;
    }
}
