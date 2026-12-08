package vigia.nucleo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cargas de las tramas cliente↔{@code MainServer} (interfaces.md §2) y del puerto de archivos (§2.4): codifica las
 * peticiones y decodifica las respuestas. Sin estado.
 */
public final class Mensajes {
    private Mensajes() {}

    // ------------------------------------------------------------------ peticiones

    public static byte[] clientHello(long reqId, String idCliente, int papel) {
        return new Escritor().u64(reqId).str(idCliente).u8(papel).aBytes();
    }

    public static byte[] submit(long reqId, byte[] entrada) {
        return new Escritor().u64(reqId).bytes(entrada).aBytes();
    }

    public static byte[] historyReq(long reqId, long despuesDe, long limite) {
        return new Escritor().u64(reqId).u64(despuesDe).u32(limite).aBytes();
    }

    public static byte[] subscribe(long reqId, long desde) {
        return new Escritor().u64(reqId).u64(desde).aBytes();
    }

    public static byte[] enroll(long reqId, String origen, long seq, String nombre, List<byte[]> fotos) {
        Escritor e = new Escritor().u64(reqId).str(origen).u64(seq).str(nombre).u16(fotos.size());
        for (byte[] f : fotos) e.bytes(f);
        return e.aBytes();
    }

    public static byte[] modelActivate(long reqId, int tipoModelo, byte[] sha) {
        return new Escritor().u64(reqId).u8(tipoModelo).bytes(sha).aBytes();
    }

    public static byte[] catalogReq(long reqId) {
        return new Escritor().u64(reqId).aBytes();
    }

    public static byte[] filePut(long reqId, byte[] sha, byte[] datos) {
        return new Escritor().u64(reqId).bytes(sha).bytes(datos).aBytes();
    }

    public static byte[] fileGet(long reqId, byte[] sha) {
        return new Escritor().u64(reqId).bytes(sha).aBytes();
    }

    // ------------------------------------------------------------------ respuestas

    public static final class Fallo {
        public final int codigo;
        public final long reqId;
        public final String mensaje;

        Fallo(int codigo, long reqId, String mensaje) {
            this.codigo = codigo;
            this.reqId = reqId;
            this.mensaje = mensaje;
        }

        public ErrorRemoto excepcion() {
            return new ErrorRemoto(codigo, mensaje);
        }
    }

    public static Fallo error(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        Fallo f = new Fallo(l.u16(), l.u64(), l.str());
        l.fin();
        return f;
    }

    public static final class Bienvenida {
        public long reqId;
        public int idNodo;
        public int idLider;
        public long indice;
        public final List<Direccion> instancias = new ArrayList<>();
    }

    public static Bienvenida clientWelcome(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        Bienvenida b = new Bienvenida();
        b.reqId = l.u64();
        b.idNodo = l.u8();
        b.idLider = l.u8();
        b.indice = l.u64();
        int n = l.u16();
        for (int i = 0; i < n; i++) {
            int id = l.u8();
            String host = l.str();
            b.instancias.add(new Direccion(id, host, l.u16(), l.u16()));
        }
        l.fin();
        return b;
    }

    public static final class Redireccion {
        public final int idNodo;
        public final String host;
        public final int puertoClientes;

        Redireccion(int idNodo, String host, int puertoClientes) {
            this.idNodo = idNodo;
            this.host = host;
            this.puertoClientes = puertoClientes;
        }
    }

    public static Redireccion redirect(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        Redireccion r = new Redireccion(l.u8(), l.str(), l.u16());
        l.fin();
        return r;
    }

    /** {@code SUBMIT_OK}, {@code SUBSCRIBE_OK}: {@code reqId} e índice. */
    public static final class Indice {
        public final long reqId;
        public final long indice;

        Indice(long reqId, long indice) {
            this.reqId = reqId;
            this.indice = indice;
        }
    }

    public static Indice indice(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        Indice i = new Indice(l.u64(), l.u64());
        l.fin();
        return i;
    }

    /** Una entrada del log tal como la ven los clientes. */
    public static final class Evento {
        public final long indice;
        public final byte[] entrada;

        public Evento(long indice, byte[] entrada) {
            this.indice = indice;
            this.entrada = entrada;
        }
    }

    public static Evento evento(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        Evento e = new Evento(l.u64(), l.bytes());
        l.fin();
        return e;
    }

    public static final class Historia {
        public long reqId;
        public boolean hayMas;
        public final List<Evento> entradas = new ArrayList<>();
    }

    public static Historia historyResp(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        Historia h = new Historia();
        h.reqId = l.u64();
        h.hayMas = l.u8() != 0;
        long n = l.u32();
        for (long i = 0; i < n; i++) h.entradas.add(new Evento(l.u64(), l.bytes()));
        l.fin();
        return h;
    }

    public static final class Camara {
        public final int id;
        public final String nombre;
        public final String url;

        public Camara(int id, String nombre, String url) {
            this.id = id;
            this.nombre = nombre;
            this.url = url;
        }
    }

    public static final class Catalogo {
        public long reqId;
        public long indice;
        public long versionEmbeddings;
        public long versionDetector;
        public final Map<Integer, String> personas = new LinkedHashMap<>();
        public final List<Camara> camaras = new ArrayList<>();
    }

    public static Catalogo catalog(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        Catalogo c = new Catalogo();
        c.reqId = l.u64();
        c.indice = l.u64();
        c.versionEmbeddings = l.u32();
        c.versionDetector = l.u32();
        int np = l.u16();
        for (int i = 0; i < np; i++) {
            int id = (int) l.u32();
            c.personas.put(id, l.str());
        }
        int nc = l.u16();
        for (int i = 0; i < nc; i++) {
            int id = l.u16();
            String nombre = l.str();
            c.camaras.add(new Camara(id, nombre, l.str()));
        }
        l.fin();
        return c;
    }

    public static final class AltaOk {
        public final long reqId;
        public final long indice;
        public final long personaId;

        AltaOk(long reqId, long indice, long personaId) {
            this.reqId = reqId;
            this.indice = indice;
            this.personaId = personaId;
        }
    }

    /** {@code ENROLL_OK} (y {@code MODEL_ACTIVATE_OK}, que tiene la misma forma con la versión al final). */
    public static AltaOk enrollOk(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        AltaOk a = new AltaOk(l.u64(), l.u64(), l.u32());
        l.fin();
        return a;
    }

    /** Los primeros campos de {@code STATE_RESP}; el resto (progreso y contadores) no le sirve al cliente. */
    public static final class EstadoNodo {
        public final int idNodo;
        public final int algoritmo;
        public final String corrida;

        EstadoNodo(int idNodo, int algoritmo, String corrida) {
            this.idNodo = idNodo;
            this.algoritmo = algoritmo;
            this.corrida = corrida;
        }

        public String nombreAlgoritmo() {
            switch (algoritmo) {
                case 2: return "VR";
                case 3: return "Tendermint";
                case 4: return "Narwhal";
                case 5: return "HotStuff";
                default: return "algoritmo " + algoritmo;
            }
        }
    }

    public static EstadoNodo stateResp(byte[] carga) throws MalFormada {
        Lector l = new Lector(carga);
        int id = l.u8();
        l.str(); // lenguaje
        return new EstadoNodo(id, l.u8(), l.str());
    }
}
