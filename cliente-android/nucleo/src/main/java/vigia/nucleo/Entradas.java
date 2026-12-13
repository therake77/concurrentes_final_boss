package vigia.nucleo;

import java.nio.charset.StandardCharsets;

/**
 * Sobre y cuerpos de las entradas del log que el cliente lee o escribe (maquina-estados.md §1 y §2). La vista para
 * clientes (§5) cambia cada entrada rechazada por una lápida de tipo 0, que se ignora.
 */
public final class Entradas {
    private Entradas() {}

    public static final int LAPIDA = 0;
    public static final int DETECTION = 1;
    public static final int MANUAL_ENTRY = 2;
    public static final int PERSON_ADD = 3;
    public static final int MODEL_ACTIVE = 5;
    public static final int CAMERA_ADD = 6;
    public static final int CAMERA_REMOVE = 7;

    public static final int MAX_BYTES_TEXTO = 500;
    public static final int MAX_BYTES_NOMBRE = 60;

    /** {@code u8 tipoEntrada | str origen | u64 seq | cuerpo}. */
    public static final class Sobre {
        public final int tipo;
        public final String origen;
        public final long seq;
        public final byte[] cuerpo;

        public Sobre(int tipo, String origen, long seq, byte[] cuerpo) {
            this.tipo = tipo;
            this.origen = origen;
            this.seq = seq;
            this.cuerpo = cuerpo;
        }

        public byte[] codificar() {
            return new Escritor().u8(tipo).str(origen).u64(seq).crudo(cuerpo).aBytes();
        }
    }

    public static Sobre sobre(byte[] entrada) throws MalFormada {
        Lector l = new Lector(entrada);
        int tipo = l.u8();
        String origen = l.str();
        long seq = l.u64();
        return new Sobre(tipo, origen, seq, l.crudo(l.restante()));
    }

    /** Una cara dentro de un frame. {@code persona} 0 es «desconocido». */
    public static final class Caja {
        public final int x;
        public final int y;
        public final int ancho;
        public final int alto;
        public final int persona;
        public final float similitud;

        public Caja(int x, int y, int ancho, int alto, int persona, float similitud) {
            this.x = x;
            this.y = y;
            this.ancho = ancho;
            this.alto = alto;
            this.persona = persona;
            this.similitud = similitud;
        }
    }

    public static final class Deteccion {
        public final int instancia;
        public final int camara;
        public final long horaMs;
        public final long versionModelo;
        public final byte[] frame;
        public final Caja[] cajas;

        public Deteccion(int instancia, int camara, long horaMs, long versionModelo, byte[] frame, Caja[] cajas) {
            this.instancia = instancia;
            this.camara = camara;
            this.horaMs = horaMs;
            this.versionModelo = versionModelo;
            this.frame = frame;
            this.cajas = cajas;
        }

        /** Transacción del benchmark (D-20): no viene de ninguna cámara y no tiene frame. */
        public boolean sintetica() {
            return instancia == 0;
        }

        public byte[] cuerpo() {
            Escritor e = new Escritor().u8(instancia).u16(camara).u64(horaMs).u32(versionModelo).bytes(frame)
                    .u16(cajas.length);
            for (Caja c : cajas) {
                e.u16(c.x).u16(c.y).u16(c.ancho).u16(c.alto).u32(c.persona).f32(c.similitud);
            }
            return e.aBytes();
        }
    }

    public static Deteccion deteccion(byte[] cuerpo) throws MalFormada {
        Lector l = new Lector(cuerpo);
        int instancia = l.u8();
        int camara = l.u16();
        long hora = l.u64();
        long version = l.u32();
        byte[] frame = l.sha();
        int n = l.u16();
        if (n * 16 != l.restante()) throw new MalFormada("DETECTION con " + n + " cajas y " + l.restante() + " bytes");
        Caja[] cajas = new Caja[n];
        for (int i = 0; i < n; i++) {
            cajas[i] = new Caja(l.u16(), l.u16(), l.u16(), l.u16(), (int) l.u32(), l.f32());
        }
        l.fin();
        return new Deteccion(instancia, camara, hora, version, frame, cajas);
    }

    /** El nombre de un {@code PERSON_ADD}; el id lo asigna la máquina de estados (cantidad de personas + 1). */
    public static String nombrePersona(byte[] cuerpo) throws MalFormada {
        return new Lector(cuerpo).str();
    }

    public static Mensajes.Camara altaCamara(byte[] cuerpo) throws MalFormada {
        Lector l = new Lector(cuerpo);
        int id = l.u16();
        String url = l.str();
        String nombre = l.str();
        l.fin();
        return new Mensajes.Camara(id, nombre, url);
    }

    public static int bajaCamara(byte[] cuerpo) throws MalFormada {
        Lector l = new Lector(cuerpo);
        int id = l.u16();
        l.fin();
        return id;
    }

    /** Tipo del modelo de un {@code MODEL_ACTIVE} (1 detector, 2 embeddings). */
    public static int tipoModelo(byte[] cuerpo) throws MalFormada {
        return new Lector(cuerpo).u8();
    }

    public static String textoManual(byte[] cuerpo) throws MalFormada {
        Lector l = new Lector(cuerpo);
        String t = l.str();
        l.fin();
        return t;
    }

    /** Sobre completo de un {@code MANUAL_ENTRY}. */
    public static byte[] manual(String origen, long seq, String texto) {
        return new Sobre(MANUAL_ENTRY, origen, seq, new Escritor().str(texto).aBytes()).codificar();
    }

    public static int bytesUtf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    /** {@code s} recortada para que mida como mucho {@code max} bytes en UTF-8, sin partir un carácter. */
    public static String recortarUtf8(String s, int max) {
        int total = 0;
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int n = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
            if (total + n > max) break;
            total += n;
            i += Character.charCount(cp);
        }
        return s.substring(0, i);
    }
}
