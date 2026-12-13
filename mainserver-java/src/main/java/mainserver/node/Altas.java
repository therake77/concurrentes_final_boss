package mainserver.node;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import mainserver.camaras.ImagenGris;
import mainserver.detector.Deteccion;
import mainserver.detector.Detector;
import mainserver.detector.DetectorException;
import mainserver.ia.ClienteIA;
import mainserver.reconocimiento.Galeria;
import mainserver.reconocimiento.ModelosDetector;
import mainserver.wire.MessageType;
import mainserver.wire.Sobre;
import mainserver.wire.WireWriter;

/**
 * Alta de una persona ({@code ENROLL}, interfaces.md §2.5, arquitectura.md §7): cada foto pasa por el mismo
 * detector que un frame, se guarda su recorte en el almacén, se piden los embeddings con el modelo vigente y se
 * propone {@code PERSON_ADD} con el prototipo (promedio normalizado). No hay reentrenamiento.
 *
 * <p>Errores: {@code 22} foto ausente o ilegible, {@code 20} sin rostro, {@code 21} más de un rostro, {@code 23} sin
 * controller, {@code 30–35} el resultado de la máquina de estados, {@code 99} sin detector activo. Si sale
 * {@code 34 VERSIÓN_OBSOLETA} (cambió el modelo en medio) se repiten los embeddings con la versión nueva y se propone
 * con la clave de la instancia y un {@code seq} nuevo, para no ocupar una clave futura del cliente.
 *
 * <p><b>Hilos:</b> {@code altas} (2, daemon): un alta tarda (lee fotos, detecta, espera embeddings) y no debe frenar
 * al lector de la conexión. <b>Candados:</b> ninguno propio.
 */
final class Altas {
    static final long PLAZO_EMBED_MS = 15_000;
    static final long PLAZO_DETECTOR_MS = 15_000;
    static final int REINTENTOS = 3;

    /** Falla del alta con su código de {@code ERROR}. */
    static final class Falla extends Exception {
        private static final long serialVersionUID = 1L;
        final int codigo;

        Falla(int codigo, String mensaje) {
            super(mensaje);
            this.codigo = codigo;
        }
    }

    private final Node node;
    private final ClienteIA ia;
    private final ModelosDetector modelos;
    private final float umbralDetector;
    private final ExecutorService hilos = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "altas");
        t.setDaemon(true);
        return t;
    });

    Altas(Node node, ClienteIA ia, ModelosDetector modelos, float umbralDetector) {
        this.node = node;
        this.ia = ia;
        this.modelos = modelos;
        this.umbralDetector = umbralDetector;
    }

    /** {@code ENROLL} desde el puerto de clientes: responde por {@code c} cuando termina. */
    void enroll(Conn c, byte[] payload) {
        long reqId;
        String origen, nombre;
        long seq;
        List<byte[]> fotos = new ArrayList<>();
        try {
            In in = new In(payload);
            reqId = in.u64();
            origen = in.str();
            seq = in.u64();
            nombre = in.str();
            int n = in.u16();
            for (int i = 0; i < n; i++) {
                byte[] s = in.bytes();
                if (s.length != 32) throw new In.Malformed("sha de " + s.length + " bytes");
                fotos.add(s);
            }
            in.end();
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, 0, Applier.errorText(1)));
            return;
        }
        final long req = reqId;
        hilos.execute(() -> {
            try {
                long[] r = alta(origen, seq, nombre, fotos);
                c.send(MessageType.ENROLL_OK, new WireWriter().u64(req).u64(r[0]).u32(r[1]).toBytes());
            } catch (Falla f) {
                c.send(MessageType.ERROR, Node.error(f.codigo, req, f.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                c.send(MessageType.ERROR, Node.error(99, req, "interno: " + e));
            }
        });
    }

    /** Devuelve {@code {índice, personaId}}. */
    long[] alta(String origen, long seq, String nombre, List<byte[]> fotos) throws Falla, InterruptedException {
        if (fotos.size() < 3 || fotos.size() > 10) throw new Falla(31, "el alta lleva de 3 a 10 fotos");
        // 1. Cada foto: almacén, decodificado, detector (un solo rostro), recorte al almacén.
        List<byte[]> recortes = new ArrayList<>();
        List<byte[]> shaRecortes = new ArrayList<>();
        for (int i = 0; i < fotos.size(); i++) {
            byte[] jpeg = esperar(node.files().leer(fotos.get(i)), 10_000);
            if (jpeg == null) throw new Falla(22, "la foto " + (i + 1) + " no está en el almacén");
            ImagenGris img;
            try {
                img = ImagenGris.decodificar(jpeg);
            } catch (IOException e) {
                throw new Falla(22, "la foto " + (i + 1) + " no es un JPEG legible");
            }
            List<Deteccion> caras = detectar(img, i + 1);
            if (caras.isEmpty()) throw new Falla(20, "la foto " + (i + 1) + " no tiene rostro");
            if (caras.size() > 1) throw new Falla(21, "la foto " + (i + 1) + " tiene " + caras.size() + " rostros");
            byte[] recorte = caras.get(0).recorte();
            byte[] sha = esperar(node.files().guardar(recorte), 10_000);
            if (sha == null) throw new Falla(5, "no se pudo guardar el recorte de la foto " + (i + 1));
            recortes.add(recorte);
            shaRecortes.add(sha);
        }
        // 2. Embeddings con el modelo vigente y PERSON_ADD; si el modelo cambió en medio, otra vez.
        String o = origen;
        long s = seq;
        for (int intento = 0; intento < REINTENTOS; intento++) {
            int version;
            byte[] shaModelo;
            synchronized (node.sm) {
                version = node.sm.versionEmbeddings();
                shaModelo = version == 0 ? null : node.sm.shaEmbeddings(version);
            }
            if (version == 0) throw new Falla(34, "no hay modelo de embeddings activo");
            float[][] v;
            try {
                if (ia == null) throw new ClienteIA.SinIA("sin controllers configurados");
                v = ia.embed(shaModelo, recortes, PLAZO_EMBED_MS).get(PLAZO_EMBED_MS + 1000, TimeUnit.MILLISECONDS);
            } catch (ClienteIA.SinIA e) {
                throw new Falla(23, Applier.errorText(23));
            } catch (ExecutionException | TimeoutException e) {
                throw new Falla(23, Applier.errorText(23) + ": " + (e.getCause() != null ? e.getCause().getMessage() : e));
            }
            float[] proto = Galeria.prototipo(Arrays.asList(v));
            WireWriter w = new WireWriter().str(nombre).u16(fotos.size());
            for (int i = 0; i < fotos.size(); i++) w.bytes(fotos.get(i)).bytes(shaRecortes.get(i));
            w.u32(version).u32(proto.length);
            for (float x : proto) w.u32(Float.floatToIntBits(x));
            Proponedor.Aplicada a = esperar(node.proponedor().proponer(
                    new Sobre(MaquinaEstados.PERSON_ADD, o, s, w.toBytes())), 30_000);
            if (a == null) throw new Falla(5, Applier.errorText(5));
            if (a.resultado() == StateMachine.OK) return new long[] {a.indice(), personaId(nombre, fotos)};
            if (a.resultado() != MaquinaEstados.VERSION_OBSOLETA) {
                int cod = a.resultado() == StateMachine.INTERNAL ? 99 : a.resultado();
                throw new Falla(cod, Applier.errorText(cod));
            }
            o = node.proponedor().origen();
            s = node.proponedor().siguienteSeq();
        }
        throw new Falla(34, "el modelo cambió durante el alta varias veces; reintentar");
    }

    private List<Deteccion> detectar(ImagenGris img, int foto) throws Falla, InterruptedException {
        long limite = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PLAZO_DETECTOR_MS);
        while (true) {
            byte[] sha;
            synchronized (node.sm) {
                sha = node.sm.versionDetector() == 0 ? null : node.sm.shaDetector();
            }
            if (sha == null) throw new Falla(99, "no hay modelo de detector activo");
            Detector d = modelos.tomar(sha);
            if (d != null) {
                try {
                    return d.detectar(img, umbralDetector);
                } catch (DetectorException e) {
                    throw new Falla(22, "la foto " + foto + " no se puede procesar: " + e.getMessage());
                } finally {
                    modelos.devolver(sha, d);
                }
            }
            if (System.nanoTime() - limite > 0) {
                throw new Falla(99, "detector no disponible: " + modelos.error());
            }
            Thread.sleep(200);
        }
    }

    /** La persona que acaba de agregarse: la de mayor id con ese nombre y esas fotos. */
    private long personaId(String nombre, List<byte[]> fotos) {
        long id = 0;
        for (MaquinaEstados.Persona p : node.sm.personas()) {
            if (!p.nombre().equals(nombre) || p.fotos().size() != fotos.size()) continue;
            boolean iguales = true;
            for (int i = 0; i < fotos.size(); i++) iguales &= Arrays.equals(p.fotos().get(i), fotos.get(i));
            if (iguales) id = Math.max(id, p.id());
        }
        return id;
    }

    /** Espera un futuro; {@code null} si falla o vence. */
    static <T> T esperar(java.util.concurrent.CompletableFuture<T> f, long ms) throws InterruptedException {
        try {
            return f.get(ms, TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException e) {
            return null;
        }
    }
}
