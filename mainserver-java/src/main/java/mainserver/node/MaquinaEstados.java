package mainserver.node;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import mainserver.wire.Sobre;
import mainserver.wire.WireWriter;

/**
 * Máquina de estados de {@code MainServer} según {@code maquina-estados.md} v1: sobre con idempotencia, las 9
 * entradas ({@code DETECTION}, {@code MANUAL_ENTRY}, {@code PERSON_ADD}, {@code MODEL_ACTIVE}, {@code CAMERA_ADD},
 * {@code CAMERA_REMOVE}, {@code INSTANCE_DOWN}, {@code INSTANCE_UP}, {@code TRAIN_REQUEST}), resultados, forma
 * canónica ({@link #stateHash()}) y vista para clientes.
 *
 * <p>Determinista: no lee relojes, ni archivos, ni la red. Las comprobaciones de punto flotante se hacen en
 * {@code double} con la semántica estricta de Java.
 *
 * <p><b>Candado:</b> el monitor de la instancia protege todo el estado. La aplica un solo hilo (el aplicador); los
 * hilos de clientes, de cámaras y de monitores leen con los métodos {@code synchronized}.
 */
public final class MaquinaEstados implements StateMachine {
    // Tipos de entrada (maquina-estados.md §2).
    public static final int DETECTION = 1, MANUAL_ENTRY = 2, PERSON_ADD = 3, MODEL_ACTIVE = 5, CAMERA_ADD = 6,
            CAMERA_REMOVE = 7, INSTANCE_DOWN = 8, INSTANCE_UP = 9, TRAIN_REQUEST = 10;
    // Resultados (§3).
    public static final int TIPO_DESCONOCIDO = 30, CAMPO_INVALIDO = 31, YA_EXISTE = 32, NO_EXISTE = 33,
            VERSION_OBSOLETA = 34, GALERIA_DESACTUALIZADA = 35;
    public static final int DIM = 128;
    public static final int MODELO_DETECTOR = 1, MODELO_EMBEDDINGS = 2;

    /** Sobre vacío de tipo 0 que ven los clientes en lugar de una entrada rechazada (§5). */
    public static final byte[] LAPIDA = new Sobre(0, "", 0, new byte[0]).codificar();
    private static final byte[] SHA_CERO = new byte[32];

    public record Persona(int id, String nombre, List<byte[]> fotos, List<byte[]> recortes, float[] prototipo) {}

    public record Camara(int id, String url, String nombre) {}

    /** Clave de idempotencia: origen byte a byte (UTF-8, sin signo) y luego seq sin signo. */
    record Clave(String origen, long seq) implements Comparable<Clave> {
        @Override
        public int compareTo(Clave o) {
            int c = Arrays.compareUnsigned(origen.getBytes(StandardCharsets.UTF_8),
                    o.origen.getBytes(StandardCharsets.UTF_8));
            return c != 0 ? c : Long.compareUnsigned(seq, o.seq);
        }
    }

    /** Cuerpo mal formado: termina en {@code MAL_FORMADA}. */
    private static final class Mal extends Exception {
        private static final long serialVersionUID = 1L;

        Mal() {
            super(null, null, false, false);
        }
    }

    /** Validación fallida con su código. */
    private static final class Rechazo extends Exception {
        private static final long serialVersionUID = 1L;
        final int codigo;

        Rechazo(int codigo) {
            super(null, null, false, false);
            this.codigo = codigo;
        }
    }

    private final int n;
    private final TreeMap<Clave, long[]> idem = new TreeMap<>();
    private final List<byte[]> original = new ArrayList<>();
    private final List<byte[]> vista = new ArrayList<>();
    private byte[] hashHistorial = new byte[32];
    private long ultimo;

    private final TreeMap<Integer, Persona> personas = new TreeMap<>();
    private final TreeMap<Integer, Camara> camaras = new TreeMap<>();
    private final boolean[] vivas;
    private int versionDetector;
    private byte[] shaDetector;
    private final List<byte[]> versionesEmbeddings = new ArrayList<>();
    private final TreeSet<Long> trabajos = new TreeSet<>();
    private long detecciones;
    private final Set<String> blobs = new HashSet<>();

    /** @param n cantidad de instancias configuradas en el clúster (ids 1 a N). */
    public MaquinaEstados(int n) {
        if (n < 1 || n > 255) throw new IllegalArgumentException("N fuera de rango: " + n);
        this.n = n;
        this.vivas = new boolean[n + 1];
        Arrays.fill(vivas, 1, n + 1, true);
    }

    // ------------------------------------------------------------------ aplicación (§3)

    @Override
    public synchronized Applied apply(long index, byte[] bytes) {
        if (index != ultimo + 1) {
            throw new IllegalStateException("índice " + index + " fuera de orden; esperaba " + (ultimo + 1));
        }
        Sobre s = null;
        int resultado;
        long idxOriginal = 0;
        int resOriginal = 0;
        List<String> nuevos = new ArrayList<>();
        if (bytes.length == 0) {
            resultado = INTERNAL;
        } else {
            s = Sobre.decodificar(bytes);
            int largoOrigen = s == null ? 0 : s.origen().getBytes(StandardCharsets.UTF_8).length;
            if (s == null || largoOrigen < 1 || largoOrigen > 64) {
                s = null;
                resultado = BAD_REQUEST;
            } else {
                Clave k = new Clave(s.origen(), s.seq());
                long[] previa = idem.get(k);
                if (previa != null) {
                    resultado = DUPLICATE;
                    idxOriginal = previa[0];
                    resOriginal = (int) previa[1];
                } else {
                    resultado = aplicarTipo(s, index, nuevos);
                    idem.put(k, new long[] {index, resultado});
                }
            }
        }
        ultimo = index;
        original.add(bytes);
        vista.add(resultado == OK ? bytes : LAPIDA);
        hashHistorial = Hashes.chain(hashHistorial, index, bytes);
        if (resultado != OK) nuevos.clear();
        return new Applied(index, resultado, s, idxOriginal, resOriginal, nuevos);
    }

    private int aplicarTipo(Sobre s, long index, List<String> nuevos) {
        try {
            In in = new In(s.cuerpo());
            switch (s.tipo()) {
                case DETECTION: return deteccion(in, nuevos);
                case MANUAL_ENTRY: return manual(in);
                case PERSON_ADD: return persona(in, nuevos);
                case MODEL_ACTIVE: return modelo(in);
                case CAMERA_ADD: return camaraAdd(in);
                case CAMERA_REMOVE: return camaraRemove(in);
                case INSTANCE_DOWN: return instancia(in, false);
                case INSTANCE_UP: return instancia(in, true);
                case TRAIN_REQUEST: return entrenamiento(in, index);
                default: return TIPO_DESCONOCIDO;
            }
        } catch (Mal | In.Malformed m) {
            return BAD_REQUEST;
        } catch (Rechazo r) {
            return r.codigo;
        }
    }

    // ------------------------------------------------------------------ entradas (§2)

    private record Caja(int x, int y, int ancho, int alto, long persona, float similitud) {}

    private int deteccion(In in, List<String> nuevos) throws In.Malformed, Mal, Rechazo {
        int inst = in.u8();
        int cam = in.u16();
        in.u64();
        long version = in.u32();
        byte[] frame = sha(in);
        int k = in.u16();
        List<Caja> cajas = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            cajas.add(new Caja(in.u16(), in.u16(), in.u16(), in.u16(), in.u32(), f32(in)));
        }
        fin(in);
        if (inst == 0) {
            if (cam != 0) throw new Rechazo(CAMPO_INVALIDO);
            for (Caja c : cajas) if (c.persona() != 0) throw new Rechazo(CAMPO_INVALIDO);
        } else {
            if (inst > n) throw new Rechazo(CAMPO_INVALIDO);
            if (!camaras.containsKey(cam)) throw new Rechazo(NO_EXISTE);
            if (version < 1 || version > versionesEmbeddings.size()) throw new Rechazo(CAMPO_INVALIDO);
        }
        if (k < 1 || k > 32) throw new Rechazo(CAMPO_INVALIDO);
        for (Caja c : cajas) {
            if (c.ancho() == 0 || c.alto() == 0) throw new Rechazo(CAMPO_INVALIDO);
            if (c.persona() != 0 && !personas.containsKey((int) c.persona())) throw new Rechazo(NO_EXISTE);
            float sim = c.similitud();
            if (Float.isNaN(sim) || sim < -1f || sim > 1f) throw new Rechazo(CAMPO_INVALIDO);
        }
        detecciones++;
        if (inst != 0 && !Arrays.equals(frame, SHA_CERO)) referenciar(frame, nuevos);
        return OK;
    }

    private int manual(In in) throws In.Malformed, Mal, Rechazo {
        String texto = in.str();
        fin(in);
        int largo = texto.getBytes(StandardCharsets.UTF_8).length;
        if (largo < 1 || largo > 500) throw new Rechazo(CAMPO_INVALIDO);
        return OK;
    }

    private int persona(In in, List<String> nuevos) throws In.Malformed, Mal, Rechazo {
        String nombre = in.str();
        int k = in.u16();
        List<byte[]> fotos = new ArrayList<>();
        List<byte[]> recortes = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            fotos.add(sha(in));
            recortes.add(sha(in));
        }
        long version = in.u32();
        float[] proto = vec(in);
        fin(in);
        int largo = nombre.getBytes(StandardCharsets.UTF_8).length;
        if (largo < 1 || largo > 60 || k < 3 || k > 10) throw new Rechazo(CAMPO_INVALIDO);
        if (version == 0 || version != versionesEmbeddings.size()) throw new Rechazo(VERSION_OBSOLETA);
        validarPrototipo(proto);
        int id = personas.size() + 1;
        personas.put(id, new Persona(id, nombre, List.copyOf(fotos), List.copyOf(recortes), proto));
        for (int i = 0; i < k; i++) {
            referenciar(fotos.get(i), nuevos);
            referenciar(recortes.get(i), nuevos);
        }
        return OK;
    }

    private int modelo(In in) throws In.Malformed, Mal, Rechazo {
        int tipo = in.u8();
        byte[] sha = sha(in);
        TreeMap<Integer, float[]> galeria = new TreeMap<>();
        List<Long> ids = new ArrayList<>();
        List<float[]> protos = new ArrayList<>();
        if (tipo == MODELO_EMBEDDINGS) {
            int k = in.u16();
            for (int i = 0; i < k; i++) {
                ids.add(in.u32());
                protos.add(vec(in));
            }
        }
        fin(in);
        if (tipo != MODELO_DETECTOR && tipo != MODELO_EMBEDDINGS) throw new Rechazo(CAMPO_INVALIDO);
        byte[] vigente = tipo == MODELO_DETECTOR ? shaDetector
                : versionesEmbeddings.isEmpty() ? null : versionesEmbeddings.get(versionesEmbeddings.size() - 1);
        if (vigente != null && Arrays.equals(vigente, sha)) throw new Rechazo(YA_EXISTE);
        if (tipo == MODELO_DETECTOR) {
            versionDetector++;
            shaDetector = sha;
            return OK;
        }
        if (ids.size() != personas.size()) throw new Rechazo(GALERIA_DESACTUALIZADA);
        long anterior = 0;
        for (long id : ids) {
            if (id <= anterior || !personas.containsKey((int) Math.min(id, Integer.MAX_VALUE)))
                throw new Rechazo(GALERIA_DESACTUALIZADA);
            anterior = id;
        }
        for (float[] p : protos) validarPrototipo(p);
        for (int i = 0; i < ids.size(); i++) galeria.put((int) (long) ids.get(i), protos.get(i));
        versionesEmbeddings.add(sha);
        for (Map.Entry<Integer, float[]> e : galeria.entrySet()) {
            Persona p = personas.get(e.getKey());
            personas.put(p.id(), new Persona(p.id(), p.nombre(), p.fotos(), p.recortes(), e.getValue()));
        }
        return OK;
    }

    private int camaraAdd(In in) throws In.Malformed, Mal, Rechazo {
        int cam = in.u16();
        String url = in.str();
        String nombre = in.str();
        fin(in);
        int lu = url.getBytes(StandardCharsets.UTF_8).length;
        int ln = nombre.getBytes(StandardCharsets.UTF_8).length;
        if (cam < 1 || lu < 1 || lu > 200 || !url.startsWith("http://") || ln < 1 || ln > 60)
            throw new Rechazo(CAMPO_INVALIDO);
        if (camaras.containsKey(cam)) throw new Rechazo(YA_EXISTE);
        camaras.put(cam, new Camara(cam, url, nombre));
        return OK;
    }

    private int camaraRemove(In in) throws In.Malformed, Mal, Rechazo {
        int cam = in.u16();
        fin(in);
        if (camaras.remove(cam) == null) throw new Rechazo(NO_EXISTE);
        return OK;
    }

    private int instancia(In in, boolean sube) throws In.Malformed, Mal, Rechazo {
        int id = in.u8();
        int motivo = sube ? 1 : in.u8();
        fin(in);
        if (id < 1 || id > n || motivo < 1 || motivo > 2) throw new Rechazo(CAMPO_INVALIDO);
        if (vivas[id] == sube) throw new Rechazo(YA_EXISTE);
        vivas[id] = sube;
        return OK;
    }

    private int entrenamiento(In in, long index) throws In.Malformed, Mal, Rechazo {
        int tipo = in.u8();
        int modo = in.u8();
        String arq = in.str();
        sha(in);
        byte[] base = in.bytes();
        long epocas = in.u32();
        long lote = in.u32();
        float tasa = f32(in);
        float momento = f32(in);
        float decaimiento = f32(in);
        in.u64();
        in.u16();
        fin(in);
        int la = arq.getBytes(StandardCharsets.UTF_8).length;
        boolean ok = (tipo == 1 || tipo == 2) && (modo == 1 || modo == 2) && la >= 1 && la <= 32
                && (base.length == 0 || base.length == 32) && epocas >= 1 && epocas <= 1000 && lote >= 1
                && lote <= 4096 && tasa > 0f && momento >= 0f && momento < 1f && decaimiento >= 0f;
        if (!ok) throw new Rechazo(CAMPO_INVALIDO);
        trabajos.add(index);
        return OK;
    }

    // ------------------------------------------------------------------ ayudas de lectura

    private static byte[] sha(In in) throws In.Malformed, Mal {
        byte[] b = in.bytes();
        if (b.length != 32) throw new Mal();
        return b;
    }

    private static float f32(In in) throws In.Malformed {
        return Float.intBitsToFloat((int) in.u32());
    }

    private static float[] vec(In in) throws In.Malformed, Mal {
        long k = in.u32();
        if (k > in.remaining() / 4) throw new Mal();
        float[] v = new float[(int) k];
        for (int i = 0; i < v.length; i++) v[i] = f32(in);
        return v;
    }

    private static void fin(In in) throws Mal {
        if (in.remaining() != 0) throw new Mal();
    }

    private static void validarPrototipo(float[] p) throws Rechazo {
        if (p.length != DIM) throw new Rechazo(CAMPO_INVALIDO);
        double s = 0;
        for (float f : p) {
            if (Float.isNaN(f)) throw new Rechazo(CAMPO_INVALIDO);
            s += (double) f * f;
        }
        if (Math.abs(Math.sqrt(s) - 1.0) > 1e-3) throw new Rechazo(CAMPO_INVALIDO);
    }

    private void referenciar(byte[] sha, List<String> nuevos) {
        String h = Hex.of(sha);
        if (blobs.add(h)) nuevos.add(h);
    }

    // ------------------------------------------------------------------ StateMachine

    @Override
    public synchronized long lastIndex() {
        return ultimo;
    }

    @Override
    public synchronized Object[] progress() {
        return new Object[] {ultimo, hashHistorial.clone()};
    }

    @Override
    public synchronized byte[] clientView(long index) {
        return vista.get((int) (index - 1));
    }

    @Override
    public synchronized byte[] originalEntry(long index) {
        return original.get((int) (index - 1));
    }

    @Override
    public synchronized boolean hasChunk(String chunkHex) {
        return blobs.contains(chunkHex);
    }

    @Override
    public synchronized List<String> chunkIds() {
        return new ArrayList<>(blobs);
    }

    /** {@code hashEstado} de {@code maquina-estados.md} §4. */
    @Override
    public synchronized byte[] stateHash() {
        WireWriter w = new WireWriter();
        w.raw("MSEST1".getBytes(StandardCharsets.US_ASCII)).u64(ultimo);
        w.u32(personas.size());
        for (Persona p : personas.values()) {
            w.u32(p.id()).str(p.nombre()).u16(p.fotos().size());
            for (int i = 0; i < p.fotos().size(); i++) w.bytes(p.fotos().get(i)).bytes(p.recortes().get(i));
            vecW(w, p.prototipo());
        }
        w.u16(camaras.size());
        for (Camara c : camaras.values()) w.u16(c.id()).str(c.url()).str(c.nombre());
        w.u8(n);
        for (int i = 1; i <= n; i++) w.u8(vivas[i] ? 1 : 0);
        w.u32(versionDetector).bytes(versionDetector == 0 ? new byte[0] : shaDetector);
        w.u32(versionesEmbeddings.size()).u32(versionesEmbeddings.size());
        for (int i = 0; i < versionesEmbeddings.size(); i++) w.u32(i + 1).bytes(versionesEmbeddings.get(i));
        w.u32(trabajos.size());
        for (long j : trabajos) w.u64(j);
        w.u64(detecciones);
        w.u32(idem.size());
        for (Map.Entry<Clave, long[]> e : idem.entrySet()) {
            w.str(e.getKey().origen()).u64(e.getKey().seq()).u64(e.getValue()[0]).u16((int) e.getValue()[1]);
        }
        return Hashes.sha256(w.toBytes());
    }

    private static void vecW(WireWriter w, float[] v) {
        w.u32(v.length);
        for (float f : v) w.u32(Float.floatToRawIntBits(f) & 0xFFFFFFFFL);
    }

    // ------------------------------------------------------------------ lecturas para el resto del nodo

    public synchronized int instancias() {
        return n;
    }

    public synchronized boolean viva(int id) {
        return id >= 1 && id <= n && vivas[id];
    }

    public synchronized List<Camara> camaras() {
        return new ArrayList<>(camaras.values());
    }

    public synchronized List<Persona> personas() {
        return new ArrayList<>(personas.values());
    }

    public synchronized int versionEmbeddings() {
        return versionesEmbeddings.size();
    }

    /** SHA-256 del modelo de embeddings de la versión dada (1…vigente), o {@code null}. */
    public synchronized byte[] shaEmbeddings(int version) {
        return version >= 1 && version <= versionesEmbeddings.size() ? versionesEmbeddings.get(version - 1).clone()
                : null;
    }

    public synchronized int versionDetector() {
        return versionDetector;
    }

    public synchronized byte[] shaDetector() {
        return shaDetector == null ? null : shaDetector.clone();
    }

    public synchronized List<Long> trabajos() {
        return new ArrayList<>(trabajos);
    }

    public synchronized long detecciones() {
        return detecciones;
    }

    /**
     * Cuerpo de {@code CATALOG} sin el {@code reqId} (interfaces.md §2): índice, versiones, personas y cámaras,
     * leídos de forma consistente.
     */
    public synchronized byte[] catalogo() {
        WireWriter w = new WireWriter();
        w.u64(ultimo).u32(versionesEmbeddings.size()).u32(versionDetector);
        w.u16(personas.size());
        for (Persona p : personas.values()) w.u32(p.id()).str(p.nombre());
        w.u16(camaras.size());
        for (Camara c : camaras.values()) w.u16(c.id()).str(c.nombre()).str(c.url());
        return w.toBytes();
    }

    /** Vista de solo lectura de las claves usadas, para pruebas. */
    synchronized Set<String> blobsReferenciados() {
        return Collections.unmodifiableSet(new HashSet<>(blobs));
    }
}
