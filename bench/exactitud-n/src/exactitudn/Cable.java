package exactitudn;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Tramas y mensajes de {@code interfaces.md} §1 y §3 que usa esta herramienta.
 *
 * <p>Trama: {@code largo u32 | tipo u8 | carga}, con largo = 1 + carga. Enteros big-endian,
 * {@code str = u16 + UTF-8}, {@code bytes = u32 + datos}, {@code vec = u32 n + n x f32}.
 *
 * <p>Incluye también los codificadores del lado del controller (AI_WELCOME, EMBED_RESULT, …): los usa
 * el AIController simulado de las pruebas.
 */
public final class Cable {
    private Cable() {}

    public static final int ERROR = 0x01;
    public static final int AI_HELLO = 0x90;
    public static final int AI_WELCOME = 0x91;
    public static final int EMBED = 0x94;
    public static final int EMBED_RESULT = 0x95;
    public static final int VERSION_NOT_LOADED = 0x96;
    public static final int BUSY = 0x97;

    public static final int CARGA_MAX = 1 << 20;
    public static final int BYTES_SHA = 32;
    public static final int BYTES_RECORTE = 64 * 64;
    public static final int DIM = 128;
    public static final int LOTE_MAX = 64;

    /** Una trama ya separada: tipo y carga. */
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

    public record Saludo(int idInstancia, String corrida) {}

    public record Bienvenida(String idController, int workersEmbed, int workersGrad) {}

    public record Embed(long reqId, byte[] modelo, List<byte[]> recortes) {}

    public record ResultadoEmbed(long reqId, byte[] modelo, float[][] vectores) {}

    public record SinModelo(long reqId, byte[] modelo) {}

    public record Fallo(int codigo, long reqId, String mensaje) {}

    // ---------------------------------------------------------------- tramas

    /** Bloquea hasta leer una trama entera. Un largo 0 o mayor que 1 MiB + 1 es un error fatal. */
    public static Trama leer(DataInputStream in) throws IOException {
        int largo = in.readInt();
        if (largo < 1 || largo > CARGA_MAX + 1) throw new IOException("largo de trama inválido: " + largo);
        int tipo = in.readUnsignedByte();
        byte[] carga = new byte[largo - 1];
        in.readFully(carga);
        return new Trama(tipo, carga);
    }

    /** Escribe y vacía. Quien llama debe impedir que dos hilos escriban a la vez en el mismo flujo. */
    public static void escribir(OutputStream out, Trama t) throws IOException {
        out.write(t.enCable());
        out.flush();
    }

    // ---------------------------------------------------------------- codificadores

    public static Trama aiHello(int idInstancia, String corrida) {
        Escritor e = new Escritor();
        e.u8(idInstancia);
        e.str(corrida);
        return e.trama(AI_HELLO);
    }

    public static Trama aiWelcome(String idController, int workersEmbed, int workersGrad) {
        Escritor e = new Escritor();
        e.str(idController);
        e.u16(workersEmbed);
        e.u16(workersGrad);
        return e.trama(AI_WELCOME);
    }

    public static Trama embed(long reqId, byte[] modelo, List<byte[]> recortes) {
        if (recortes.isEmpty() || recortes.size() > LOTE_MAX) {
            throw new IllegalArgumentException("EMBED lleva de 1 a " + LOTE_MAX + " recortes: " + recortes.size());
        }
        Escritor e = new Escritor();
        e.u64(reqId);
        e.sha(modelo);
        e.u16(recortes.size());
        for (byte[] r : recortes) {
            if (r.length != BYTES_RECORTE) throw new IllegalArgumentException("recorte de " + r.length + " B");
            e.bytes(r);
        }
        return e.trama(EMBED);
    }

    public static Trama embedResult(long reqId, byte[] modelo, float[][] vectores) {
        Escritor e = new Escritor();
        e.u64(reqId);
        e.sha(modelo);
        e.u16(vectores.length);
        for (float[] v : vectores) e.vec(v);
        return e.trama(EMBED_RESULT);
    }

    public static Trama versionNotLoaded(long reqId, byte[] modelo) {
        Escritor e = new Escritor();
        e.u64(reqId);
        e.sha(modelo);
        return e.trama(VERSION_NOT_LOADED);
    }

    public static Trama busy(long reqId) {
        Escritor e = new Escritor();
        e.u64(reqId);
        return e.trama(BUSY);
    }

    public static Trama error(int codigo, long reqId, String mensaje) {
        Escritor e = new Escritor();
        e.u16(codigo);
        e.u64(reqId);
        e.str(mensaje);
        return e.trama(ERROR);
    }

    // ---------------------------------------------------------------- decodificadores (estrictos)

    public static Saludo leerAiHello(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        Saludo s = new Saludo(l.u8(), l.str());
        l.fin();
        return s;
    }

    public static Bienvenida leerAiWelcome(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        Bienvenida b = new Bienvenida(l.str(), l.u16(), l.u16());
        l.fin();
        return b;
    }

    public static Embed leerEmbed(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        long reqId = l.u64();
        byte[] modelo = l.sha();
        int n = l.u16();
        if (n < 1 || n > LOTE_MAX) throw new IOException("EMBED con n = " + n);
        List<byte[]> recortes = new ArrayList<>(n);
        for (int i = 0; i < n; i++) recortes.add(l.bytesExactos(BYTES_RECORTE));
        l.fin();
        return new Embed(reqId, modelo, recortes);
    }

    public static ResultadoEmbed leerEmbedResult(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        long reqId = l.u64();
        byte[] modelo = l.sha();
        int n = l.u16();
        if (n < 1 || n > LOTE_MAX) throw new IOException("EMBED_RESULT con n = " + n);
        float[][] vectores = new float[n][];
        for (int i = 0; i < n; i++) vectores[i] = l.vec(DIM);
        l.fin();
        return new ResultadoEmbed(reqId, modelo, vectores);
    }

    public static SinModelo leerVersionNotLoaded(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        SinModelo s = new SinModelo(l.u64(), l.sha());
        l.fin();
        return s;
    }

    public static long leerBusy(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        long reqId = l.u64();
        l.fin();
        return reqId;
    }

    public static Fallo leerError(byte[] carga) throws IOException {
        Lector l = new Lector(carga);
        Fallo f = new Fallo(l.u16(), l.u64(), l.str());
        l.fin();
        return f;
    }

    // ---------------------------------------------------------------- SHA-256

    public static byte[] sha256(byte[] datos) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(datos);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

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

    private static final class Escritor {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private final DataOutputStream out = new DataOutputStream(buf);

        // Escribir en memoria no lanza IOException; se envuelve para no ensuciar las firmas.
        private interface Accion {
            void hacer() throws IOException;
        }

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

        void sha(byte[] b) {
            if (b.length != BYTES_SHA) throw new IllegalArgumentException("sha de " + b.length + " B");
            bytes(b);
        }

        void vec(float[] v) {
            u32(v.length);
            for (float f : v) seguro(() -> out.writeFloat(f));
        }

        Trama trama(int tipo) {
            return new Trama(tipo, buf.toByteArray());
        }
    }

    private static final class Lector {
        private final byte[] b;
        private int pos;

        Lector(byte[] b) {
            this.b = b;
        }

        private void exigir(long n) throws IOException {
            if (n < 0 || b.length - pos < n) throw new IOException("carga truncada");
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

        private byte[] crudo(int n) throws IOException {
            exigir(n);
            byte[] r = new byte[n];
            System.arraycopy(b, pos, r, 0, n);
            pos += n;
            return r;
        }

        String str() throws IOException {
            return new String(crudo(u16()), StandardCharsets.UTF_8);
        }

        byte[] bytesExactos(int esperado) throws IOException {
            long n = u32();
            if (n != esperado) throw new IOException("se esperaban " + esperado + " B y vienen " + n);
            return crudo(esperado);
        }

        byte[] sha() throws IOException {
            return bytesExactos(BYTES_SHA);
        }

        float[] vec(int esperado) throws IOException {
            long n = u32();
            if (n != esperado) throw new IOException("vector de " + n + " componentes, se esperaban " + esperado);
            float[] v = new float[esperado];
            for (int i = 0; i < esperado; i++) v[i] = Float.intBitsToFloat((int) entero(4));
            return v;
        }

        void fin() throws IOException {
            if (pos != b.length) throw new IOException("sobran " + (b.length - pos) + " bytes");
        }
    }
}
