package consenso;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tramas y mensajes de {@code interfaces.md} §1, §1.2 y §2 que usa el banco de pruebas, más la entrada sintética
 * de {@code maquina-estados.md} §2.1. Código propio, sin depender de las clases de {@code mainserver-java}.
 *
 * <p>Trama: {@code largo u32 | tipo u8 | carga}, con largo = 1 + carga. Enteros sin signo big-endian,
 * {@code str = u16 + UTF-8}, {@code bytes = u32 + datos}.
 *
 * <p>Sin estado: todo es estático y seguro entre hilos, salvo {@link Escritor} y {@link Lector}, que son de un
 * solo hilo.
 */
public final class Cable {
    private Cable() {}

    public static final int ERROR = 0x01;
    public static final int STATE_REQ = 0x04;
    public static final int STATE_RESP = 0x05;
    public static final int CLIENT_HELLO = 0x10;
    public static final int CLIENT_WELCOME = 0x11;
    public static final int REDIRECT = 0x12;
    public static final int SUBMIT = 0x13;
    public static final int SUBMIT_OK = 0x14;

    /** Papel 5 de {@code CLIENT_HELLO}: banco de pruebas. */
    public static final int PAPEL_BANCO = 5;
    /** Código de {@code ERROR}: sin quórum o líder desconocido; reintentar. */
    public static final int ERROR_SIN_QUORUM = 5;
    public static final int CARGA_MAX = 1 << 20;
    /** Tipo de entrada {@code DETECTION} (maquina-estados.md §2.1). */
    public static final int TIPO_DETECTION = 1;

    /** Una trama ya separada. */
    public record Trama(int tipo, byte[] carga) {
        /** Bytes exactos que viajan por el socket. */
        public byte[] enCable() {
            byte[] r = new byte[5 + carga.length];
            int largo = carga.length + 1;
            r[0] = (byte) (largo >>> 24);
            r[1] = (byte) (largo >>> 16);
            r[2] = (byte) (largo >>> 8);
            r[3] = (byte) largo;
            r[4] = (byte) tipo;
            System.arraycopy(carga, 0, r, 5, carga.length);
            return r;
        }
    }

    /** Carga mal formada o truncada. */
    public static final class Malformada extends IOException {
        private static final long serialVersionUID = 1L;

        public Malformada(String m) {
            super(m);
        }
    }

    public record Instancia(int id, String host, int puertoClientes, int puertoArchivos) {}

    public record Bienvenida(long reqId, int idNodo, int idLider, long indiceConfirmado, List<Instancia> instancias) {}

    public record Redireccion(int idNodo, String host, int puertoClientes) {}

    public record Fallo(int codigo, long reqId, String mensaje) {}

    public record SubmitOk(long reqId, long indice) {}

    /**
     * {@code STATE_RESP} (docs de Dog {@code protocolo-cable.md} §3.3, con los {@code algoritmo} de
     * {@code interfaces.md} §1.2). {@code contadores}: tipo de trama a {@code {enviadas, recibidas}}.
     */
    public record Estado(int idNodo, String lenguaje, int algoritmo, String corrida, int estado, int rol, long epoca,
            long ronda, int idLider, long confirmado, long ultimo, byte[] hash, Map<Integer, long[]> contadores) {
        /** Tramas nodo↔nodo enviadas, sumadas sobre todos los tipos. */
        public long enviadas() {
            long s = 0;
            for (long[] c : contadores.values()) s += c[0];
            return s;
        }

        public long recibidas() {
            long s = 0;
            for (long[] c : contadores.values()) s += c[1];
            return s;
        }
    }

    // ---------------------------------------------------------------- tramas

    /** Bloquea hasta leer una trama entera. Un largo 0 o mayor que 1 MiB + 1 es un error fatal. */
    public static Trama leer(DataInputStream in) throws IOException {
        int largo = in.readInt();
        if (largo < 1 || largo > CARGA_MAX + 1) throw new Malformada("largo de trama inválido: " + largo);
        int tipo = in.readUnsignedByte();
        byte[] carga = new byte[largo - 1];
        in.readFully(carga);
        return new Trama(tipo, carga);
    }

    /** No vacía el flujo. Quien llama impide que dos hilos escriban a la vez en el mismo flujo. */
    public static void escribir(OutputStream out, Trama t) throws IOException {
        out.write(t.enCable());
    }

    // ---------------------------------------------------------------- codificadores

    /** {@code CLIENT_HELLO}: {@code u64 reqId, str idCliente, u8 papel}. */
    public static Trama clientHello(long reqId, String idCliente, int papel) {
        Escritor e = new Escritor();
        e.u64(reqId);
        e.str(idCliente);
        e.u8(papel);
        return e.trama(CLIENT_HELLO);
    }

    /** {@code SUBMIT}: {@code u64 reqId, bytes entrada}. */
    public static Trama submit(long reqId, byte[] entrada) {
        Escritor e = new Escritor();
        e.u64(reqId);
        e.bytes(entrada);
        return e.trama(SUBMIT);
    }

    public static Trama stateReq() {
        return new Trama(STATE_REQ, new byte[0]);
    }

    // Los siguientes los usa el nodo falso de las pruebas.

    public static Trama submitOk(long reqId, long indice) {
        Escritor e = new Escritor();
        e.u64(reqId);
        e.u64(indice);
        return e.trama(SUBMIT_OK);
    }

    public static Trama redirect(int idNodo, String host, int puerto) {
        Escritor e = new Escritor();
        e.u8(idNodo);
        e.str(host);
        e.u16(puerto);
        return e.trama(REDIRECT);
    }

    public static Trama error(int codigo, long reqId, String mensaje) {
        Escritor e = new Escritor();
        e.u16(codigo);
        e.u64(reqId);
        e.str(mensaje);
        return e.trama(ERROR);
    }

    public static Trama clientWelcome(long reqId, int idNodo, int idLider, long indice, List<Instancia> instancias) {
        Escritor e = new Escritor();
        e.u64(reqId);
        e.u8(idNodo);
        e.u8(idLider);
        e.u64(indice);
        e.u16(instancias.size());
        for (Instancia i : instancias) {
            e.u8(i.id());
            e.str(i.host());
            e.u16(i.puertoClientes());
            e.u16(i.puertoArchivos());
        }
        return e.trama(CLIENT_WELCOME);
    }

    // ---------------------------------------------------------------- decodificadores (estrictos)

    public static Bienvenida leerBienvenida(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        long reqId = l.u64();
        int idNodo = l.u8();
        int idLider = l.u8();
        long indice = l.u64();
        int n = l.u16();
        List<Instancia> v = new ArrayList<>(n);
        for (int i = 0; i < n; i++) v.add(new Instancia(l.u8(), l.str(), l.u16(), l.u16()));
        l.fin();
        return new Bienvenida(reqId, idNodo, idLider, indice, v);
    }

    public static Redireccion leerRedireccion(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        Redireccion r = new Redireccion(l.u8(), l.str(), l.u16());
        l.fin();
        return r;
    }

    public static Fallo leerError(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        Fallo f = new Fallo(l.u16(), l.u64(), l.str());
        l.fin();
        return f;
    }

    public static SubmitOk leerSubmitOk(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        SubmitOk r = new SubmitOk(l.u64(), l.u64());
        l.fin();
        return r;
    }

    public static Estado leerEstado(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        int idNodo = l.u8();
        String lenguaje = l.str();
        int algoritmo = l.u8();
        String corrida = l.str();
        int estado = l.u8();
        int rol = l.u8();
        long epoca = l.u64();
        long ronda = l.u32();
        int idLider = l.u8();
        long confirmado = l.u64();
        long ultimo = l.u64();
        byte[] hash = l.bytes();
        int n = l.u16();
        Map<Integer, long[]> c = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int tipo = l.u8();
            long env = l.u64();
            long rec = l.u64();
            c.put(tipo, new long[] {env, rec});
        }
        l.fin();
        return new Estado(idNodo, lenguaje, algoritmo, corrida, estado, rol, epoca, ronda, idLider, confirmado, ultimo,
                hash, c);
    }

    /** Escribe un {@code STATE_RESP}; lo usa el nodo falso de las pruebas. */
    public static Trama stateResp(Estado s) {
        Escritor e = new Escritor();
        e.u8(s.idNodo());
        e.str(s.lenguaje());
        e.u8(s.algoritmo());
        e.str(s.corrida());
        e.u8(s.estado());
        e.u8(s.rol());
        e.u64(s.epoca());
        e.u32((int) s.ronda());
        e.u8(s.idLider());
        e.u64(s.confirmado());
        e.u64(s.ultimo());
        e.bytes(s.hash());
        e.u16(s.contadores().size());
        for (Map.Entry<Integer, long[]> c : s.contadores().entrySet()) {
            e.u8(c.getKey());
            e.u64(c.getValue()[0]);
            e.u64(c.getValue()[1]);
        }
        return e.trama(STATE_RESP);
    }

    // ---------------------------------------------------------------- entrada sintética

    /**
     * Sobre de {@code maquina-estados.md} §1 con una {@code DETECTION} sintética (§2.1, D-20):
     * {@code idInstancia 0}, {@code cámara 0}, versión 0, frame de 32 B en cero y {@code cajas} cajas
     * (0, 0, 1, 1) con {@code personaId 0} y similitud 0. Con una caja y los mismos {@code origen}, {@code seq} y
     * {@code horaMs} da los bytes de la entrada 24 del kit. El tamaño depende solo del largo de {@code origen} y de
     * {@code cajas}: {@code 1 + 2 + |origen| + 8 + 53 + 16 × cajas}.
     */
    public static byte[] detectionSintetica(String origen, long seq, long horaMs, int cajas) {
        if (cajas < 1 || cajas > 32) throw new IllegalArgumentException("cajas debe estar entre 1 y 32: " + cajas);
        Escritor e = new Escritor();
        e.u8(TIPO_DETECTION);
        byte[] o = origen.getBytes(StandardCharsets.UTF_8);
        if (o.length < 1 || o.length > 64) throw new IllegalArgumentException("origen de 1 a 64 B: " + o.length);
        e.str(origen);
        e.u64(seq);
        e.u8(0); // idInstancia
        e.u16(0); // cámara
        e.u64(horaMs);
        e.u32(0); // versiónModelo
        e.bytes(new byte[32]); // sha frame
        e.u16(cajas);
        for (int i = 0; i < cajas; i++) {
            e.u16(0); // x
            e.u16(0); // y
            e.u16(1); // ancho
            e.u16(1); // alto
            e.u32(0); // personaId
            e.u32(0); // similitud f32 = 0.0
        }
        return e.trama(0).carga();
    }

    // ---------------------------------------------------------------- hexadecimal

    public static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    /** Admite espacios en blanco entre los dígitos. */
    public static byte[] deHex(String texto) {
        String h = texto.replaceAll("\\s+", "");
        if (h.length() % 2 != 0) throw new IllegalArgumentException("hexadecimal de largo impar");
        byte[] r = new byte[h.length() / 2];
        for (int i = 0; i < r.length; i++) {
            int alto = Character.digit(h.charAt(2 * i), 16);
            int bajo = Character.digit(h.charAt(2 * i + 1), 16);
            if (alto < 0 || bajo < 0) throw new IllegalArgumentException("no es hexadecimal: " + texto);
            r[i] = (byte) (alto << 4 | bajo);
        }
        return r;
    }

    // ---------------------------------------------------------------- primitivas

    /** Escritor de un solo hilo sobre memoria. */
    static final class Escritor {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private final DataOutputStream out = new DataOutputStream(buf);

        private interface Accion {
            void hacer() throws IOException;
        }

        // Escribir en memoria no lanza IOException; se envuelve para no ensuciar las firmas.
        private static void seguro(Accion a) {
            try {
                a.hacer();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        void u8(int v) {
            seguro(() -> out.writeByte(v));
        }

        void u16(int v) {
            seguro(() -> out.writeShort(v));
        }

        void u32(int v) {
            seguro(() -> out.writeInt(v));
        }

        void u64(long v) {
            seguro(() -> out.writeLong(v));
        }

        void str(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            if (b.length > 0xFFFF) throw new IllegalArgumentException("str demasiado largo");
            u16(b.length);
            seguro(() -> out.write(b));
        }

        void bytes(byte[] b) {
            u32(b.length);
            seguro(() -> out.write(b));
        }

        Trama trama(int tipo) {
            return new Trama(tipo, buf.toByteArray());
        }
    }

    /** Lector de un solo hilo sobre una carga ya leída. */
    static final class Lector {
        private final byte[] b;
        private int pos;

        Lector(byte[] b) {
            this.b = b;
        }

        private void exigir(long n) throws IOException {
            if (n < 0 || b.length - pos < n) throw new Malformada("carga truncada");
        }

        private long entero(int bytes) throws IOException {
            exigir(bytes);
            long v = 0;
            for (int i = 0; i < bytes; i++) v = (v << 8) | (b[pos++] & 0xFF);
            return v;
        }

        int u8() throws IOException {
            return (int) entero(1);
        }

        int u16() throws IOException {
            return (int) entero(2);
        }

        long u32() throws IOException {
            return entero(4);
        }

        long u64() throws IOException {
            return entero(8);
        }

        String str() throws IOException {
            int n = u16();
            exigir(n);
            String s = new String(b, pos, n, StandardCharsets.UTF_8);
            pos += n;
            return s;
        }

        byte[] bytes() throws IOException {
            long n = u32();
            exigir(n);
            byte[] r = new byte[(int) n];
            System.arraycopy(b, pos, r, 0, (int) n);
            pos += (int) n;
            return r;
        }

        void fin() throws IOException {
            if (pos != b.length) throw new Malformada("sobran " + (b.length - pos) + " bytes");
        }
    }
}
