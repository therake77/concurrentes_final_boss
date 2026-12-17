package mainserver.node;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import mainserver.ia.ClienteIA;
import mainserver.ia.MensajesIA;
import mainserver.reconocimiento.Galeria;
import mainserver.wire.MessageType;
import mainserver.wire.Sobre;
import mainserver.wire.WireWriter;

/**
 * Cambio de modelo (D-11, interfaces.md §2.6) y entrenamiento:
 *
 * <ul>
 *   <li>{@code MODEL_ACTIVATE} de un cliente o {@code MODEL_READY} de un controller: primero comprueba que el archivo
 *       del modelo se consigue (de los dos tipos: con embeddings y la galería vacía nadie más lo comprobaría), y si
 *       no, {@code ERROR 10} (o {@code 23} si no hay controllers). Con el detector propone {@code MODEL_ACTIVE}; con
 *       embeddings, recalcula la galería (pide {@code EMBED} de los recortes de alta de todas las personas con el
 *       modelo nuevo) y la propone junto con el modelo. Origen {@code modelo-<16 hex del sha>-v<versión que tendrá>}
 *       y {@code seq} = intento: si varias instancias lo hacen a la vez (ven la misma versión vigente), solo una
 *       entrada tiene efecto; y volver más tarde a un modelo anterior es otra versión, otra clave. Con
 *       {@code 35 GALERÍA_DESACTUALIZADA} (alguien se dio de alta en medio) se repite con el intento siguiente.
 *   <li>Al aplicarse un {@code TRAIN_REQUEST} después de arrancar, envía {@code TRAIN} al controller (§3).
 * </ul>
 *
 * <p><b>Hilos:</b> {@code activaciones} (1, daemon): las activaciones van de a una. <b>Candados:</b> ninguno propio.
 */
final class Activaciones implements ClienteIA.Oyente {
    static final int INTENTOS = 5;

    private final Node node;
    private final ClienteIA ia;
    private final ArchivosModelos archivos;
    private final long indiceArranque;
    private final ExecutorService hilo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "activaciones");
        t.setDaemon(true);
        return t;
    });

    Activaciones(Node node, ClienteIA ia, ArchivosModelos archivos, long indiceArranque) {
        this.node = node;
        this.ia = ia;
        this.archivos = archivos;
        this.indiceArranque = indiceArranque;
    }

    void iniciar() {
        if (ia != null) ia.oyente(this);
        node.applier.alAplicar(a -> {
            if (a.resultado() != StateMachine.OK || a.indice() <= indiceArranque || a.entrada().length == 0) return;
            if ((a.entrada()[0] & 0xFF) != MaquinaEstados.TRAIN_REQUEST || ia == null) return;
            Sobre s = Sobre.decodificar(a.entrada());
            ia.entrenar(a.indice(), s.cuerpo()).whenComplete((ack, err) -> Node.log(err == null
                    ? "ia: TRAIN " + a.indice() + " aceptado (estado " + ack.estado() + ")"
                    : "ia: TRAIN " + a.indice() + " sin respuesta: " + err.getMessage()));
        });
    }

    // ------------------------------------------------------------------ ClienteIA.Oyente

    @Override
    public void modeloListo(MensajesIA.ModeloListo m) {
        Node.log("ia: MODEL_READY del trabajo " + m.jobId() + " (tipo " + m.tipo() + "); se activa");
        hilo.execute(() -> {
            try {
                activar(m.tipo(), m.sha());
            } catch (Altas.Falla f) {
                Node.log("ia: no se pudo activar el modelo del trabajo " + m.jobId() + ": " + f.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    @Override
    public void estadoEntrenamiento(MensajesIA.EstadoEntrenamiento e) {
        Node.log(String.format(java.util.Locale.ROOT, "ia: trabajo %d estado %d, época %d/%d, pérdida %.4f,"
                + " exactitud %.3f", e.jobId(), e.estado(), e.epoca(), e.epocasTotales(), e.perdida(), e.exactitud()));
    }

    // ------------------------------------------------------------------ MODEL_ACTIVATE

    void modelActivate(Conn c, byte[] payload) {
        long reqId;
        int tipo;
        byte[] sha;
        try {
            In in = new In(payload);
            reqId = in.u64();
            tipo = in.u8();
            sha = in.bytes();
            in.end();
            if (sha.length != 32) throw new In.Malformed("sha de " + sha.length + " bytes");
        } catch (In.Malformed m) {
            c.send(MessageType.ERROR, Node.error(1, 0, Applier.errorText(1)));
            return;
        }
        hilo.execute(() -> {
            try {
                long[] r = activar(tipo, sha);
                c.send(MessageType.MODEL_ACTIVATE_OK, new WireWriter().u64(reqId).u64(r[0]).u32(r[1]).toBytes());
            } catch (Altas.Falla f) {
                c.send(MessageType.ERROR, Node.error(f.codigo, reqId, f.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                c.send(MessageType.ERROR, Node.error(99, reqId, "interno: " + e));
            }
        });
    }

    /** Devuelve {@code {índice, versión}}. */
    long[] activar(int tipo, byte[] sha) throws Altas.Falla, InterruptedException {
        if (tipo != MaquinaEstados.MODELO_DETECTOR && tipo != MaquinaEstados.MODELO_EMBEDDINGS) {
            throw new Altas.Falla(31, "tipoModelo " + tipo);
        }
        // El archivo tiene que conseguirse: si no, ninguna instancia podría detectar ni calcular embeddings con él.
        if (Altas.esperar(archivos.obtener(tipo, sha), 60_000) == null) {
            if (ia == null || !ia.disponible()) throw new Altas.Falla(23, Applier.errorText(23));
            throw new Altas.Falla(10, "ningún AIController tiene el modelo " + HexFormat.of().formatHex(sha, 0, 8)
                    + "…; hay que importarlo antes (aicontroller importar)");
        }
        for (int intento = 1; intento <= INTENTOS; intento++) {
            long siguiente;
            synchronized (node.sm) {
                siguiente = (tipo == MaquinaEstados.MODELO_DETECTOR ? node.sm.versionDetector()
                        : node.sm.versionEmbeddings()) + 1L;
            }
            // La versión que tendrá forma parte de la clave: la misma activación concurrente choca (una sola tiene
            // efecto), pero reactivar este modelo después de otro es una entrada nueva.
            String origen = "modelo-" + HexFormat.of().formatHex(sha, 0, 8) + "-v" + siguiente;
            WireWriter w = new WireWriter().u8(tipo).bytes(sha);
            if (tipo == MaquinaEstados.MODELO_EMBEDDINGS) galeria(w, sha);
            Proponedor.Aplicada a = Altas.esperar(node.proponedor().proponer(
                    new Sobre(MaquinaEstados.MODEL_ACTIVE, origen, intento, w.toBytes())), 30_000);
            if (a == null) throw new Altas.Falla(5, Applier.errorText(5));
            if (a.resultado() == StateMachine.OK) {
                int v;
                synchronized (node.sm) {
                    v = tipo == MaquinaEstados.MODELO_DETECTOR ? node.sm.versionDetector() : node.sm.versionEmbeddings();
                }
                Node.log("modelos: activado el modelo " + origen + " (tipo " + tipo + ", versión " + v + ")");
                return new long[] {a.indice(), v};
            }
            if (a.resultado() != MaquinaEstados.GALERIA_DESACTUALIZADA) {
                int cod = a.resultado() == StateMachine.INTERNAL ? 99 : a.resultado();
                throw new Altas.Falla(cod, Applier.errorText(cod));
            }
        }
        throw new Altas.Falla(35, Applier.errorText(35));
    }

    /** Agrega a {@code w} la galería recalculada con el modelo {@code sha}: {@code u16 n}, {@code n × (u32 id, vec)}. */
    private void galeria(WireWriter w, byte[] sha) throws Altas.Falla, InterruptedException {
        List<MaquinaEstados.Persona> personas = node.sm.personas();
        w.u16(personas.size());
        for (MaquinaEstados.Persona p : personas) {
            List<byte[]> recortes = new ArrayList<>();
            for (byte[] s : p.recortes()) {
                byte[] r = Altas.esperar(node.files().leer(s), 10_000);
                if (r == null) throw new Altas.Falla(22, "falta el recorte de alta de la persona " + p.id());
                recortes.add(r);
            }
            float[][] v;
            try {
                if (ia == null) throw new Altas.Falla(23, Applier.errorText(23));
                v = ia.embed(sha, recortes, Altas.PLAZO_EMBED_MS).get(Altas.PLAZO_EMBED_MS + 1000, TimeUnit.MILLISECONDS);
            } catch (ExecutionException | TimeoutException e) {
                throw new Altas.Falla(23, Applier.errorText(23));
            }
            float[] proto = Galeria.prototipo(Arrays.asList(v));
            w.u32(p.id()).u32(proto.length);
            for (float x : proto) w.u32(Float.floatToIntBits(x));
        }
    }
}
