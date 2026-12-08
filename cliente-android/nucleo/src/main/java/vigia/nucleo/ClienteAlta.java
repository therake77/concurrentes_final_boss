package vigia.nucleo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Alta de una persona (interfaces.md §2.4 y §2.5): sube las fotos con {@code FILE_PUT} y envía {@code ENROLL}. Un
 * reintento de la misma {@link Solicitud} repite el mismo origen y seq.
 *
 * <p><b>Hilos:</b> no crea ninguno; {@link #enviar} bloquea y la llama un único hilo a la vez ({@code alta} en la app).
 */
public final class ClienteAlta {
    public static final int MIN_FOTOS = 3;
    public static final int MAX_FOTOS = 10;
    private static final Pattern NUMERO_DE_FOTO = Pattern.compile("foto\\D{0,3}(\\d{1,2})");

    /** Lo que se pide al clúster: el nombre, las fotos ya reducidas y la clave con la que viaja. */
    public static final class Solicitud {
        public final String nombre;
        public final List<byte[]> fotos;
        public final long seq;
        /** Falso cuando el log ya guardó un resultado bajo esta clave: repetirla daría lo mismo. */
        private boolean reutilizable = true;

        private Solicitud(String nombre, List<byte[]> fotos, long seq) {
            this.nombre = nombre;
            this.fotos = fotos;
            this.seq = seq;
        }

        /** {@code true} si pedir ese nombre con esas fotos es un reintento de esta solicitud. */
        public boolean esReintento(String otroNombre, List<byte[]> otras) {
            if (!reutilizable || !nombre.equals(otroNombre) || fotos.size() != otras.size()) return false;
            for (int i = 0; i < fotos.size(); i++) if (!Arrays.equals(fotos.get(i), otras.get(i))) return false;
            return true;
        }
    }

    public static final class Resultado {
        public final long indice;
        public final long personaId;

        Resultado(long indice, long personaId) {
            this.indice = indice;
            this.personaId = personaId;
        }
    }

    private final List<Direccion> instancias;
    private final Claves claves;
    private final Plazos plazos;
    private long reqIds;

    public ClienteAlta(List<Direccion> instancias, Claves claves, Plazos plazos) {
        this.instancias = instancias;
        this.claves = claves;
        this.plazos = plazos;
    }

    /** Motivo por el que no se puede pedir el alta, o {@code null} si el nombre y las fotos sirven. */
    public static String revisar(String nombre, int fotos) {
        int n = Entradas.bytesUtf8(nombre);
        if (n < 1) return "Escribe el nombre.";
        if (n > Entradas.MAX_BYTES_NOMBRE) return "El nombre mide " + n + " bytes; el máximo es 60.";
        if (fotos < MIN_FOTOS) return "Faltan fotos: se necesitan al menos " + MIN_FOTOS + ".";
        if (fotos > MAX_FOTOS) return "Demasiadas fotos: el máximo es " + MAX_FOTOS + ".";
        return null;
    }

    /** Número (desde 1) de la foto que menciona el mensaje de un {@code ERROR 20} o {@code 21}, o 0 si no lo dice. */
    public static int fotoSenalada(ErrorRemoto e) {
        Matcher m = NUMERO_DE_FOTO.matcher(e.detalle);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    public Solicitud preparar(String nombre, List<byte[]> fotos) {
        String motivo = revisar(nombre, fotos.size());
        if (motivo != null) throw new IllegalArgumentException(motivo);
        return new Solicitud(nombre, new ArrayList<>(fotos), claves.siguienteDeAlta());
    }

    public Resultado enviar(Solicitud s, Consumer<String> progreso) throws IOException, ErrorRemoto {
        List<byte[]> ids = new ArrayList<>();
        try (CanalArchivos archivos = new CanalArchivos(instancias, plazos)) {
            for (int i = 0; i < s.fotos.size(); i++) {
                progreso.accept("Subiendo foto " + (i + 1) + " de " + s.fotos.size() + "…");
                byte[] id = Hashes.sha256(s.fotos.get(i));
                archivos.subir(id, s.fotos.get(i));
                ids.add(id);
            }
        }
        progreso.accept("Esperando el reconocimiento y el consenso…");
        Rutas rutas = new Rutas(instancias);
        IOException corte = null;
        ErrorRemoto remoto = null;
        int intentos = 2 * instancias.size() + 2;
        int sinIa = 0;
        for (int intento = 0; intento < intentos; intento++) {
            Direccion d = rutas.actual();
            try (Conexion c = Conexion.abrir(d.host, d.puertoClientes, plazos.conexion, plazos.alta)) {
                long reqId = ++reqIds;
                c.enviar(Tipos.CLIENT_HELLO, Mensajes.clientHello(++reqIds, claves.idCliente, Tipos.PAPEL_ALTA));
                c.enviar(Tipos.ENROLL, Mensajes.enroll(reqId, claves.origen, s.seq, s.nombre, ids));
                while (true) {
                    Trama t = c.leer();
                    if (t.tipo == Tipos.ENROLL_OK) {
                        Mensajes.AltaOk ok = Mensajes.enrollOk(t.carga);
                        if (ok.reqId != reqId) continue;
                        s.reutilizable = false;
                        return new Resultado(ok.indice, ok.personaId);
                    }
                    if (t.tipo == Tipos.REDIRECT) {
                        rutas.redirigir(Mensajes.redirect(t.carga));
                        break;
                    }
                    if (t.tipo != Tipos.ERROR) continue;
                    Mensajes.Fallo f = Mensajes.error(t.carga);
                    if (f.reqId != reqId) continue;
                    remoto = f.excepcion();
                    if (f.codigo == ErrorRemoto.SIN_QUORUM) {
                        progreso.accept("Sin quórum; reintentando…");
                        rutas.siguiente();
                        pausar(500);
                        break;
                    }
                    // Otra instancia puede tener un AIController a mano: se prueba cada una una vez.
                    if (f.codigo == ErrorRemoto.SIN_IA && ++sinIa < instancias.size()) {
                        rutas.siguiente();
                        break;
                    }
                    if (f.codigo >= 30 && f.codigo <= 35) s.reutilizable = false;
                    throw remoto;
                }
            } catch (IOException e) {
                corte = e;
                progreso.accept("Sin respuesta de " + d + "; probando otra instancia…");
                rutas.siguiente();
                pausar(plazos.esperaMinima);
            }
        }
        if (remoto != null) throw remoto;
        throw corte != null ? corte : new IOException("el clúster no respondió al alta");
    }

    private static void pausar(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
