package mainserver.nodo;

import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import mainserver.config.ClusterConfig;
import mainserver.consensus.EngineContext;
import mainserver.consensus.PeerTransport;
import mainserver.consensus.Role;
import mainserver.narwhal.Dag;
import mainserver.narwhal.NarwhalEngine;
import mainserver.narwhal.Vertex;
import mainserver.node.In;
import mainserver.node.Wal;
import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import mainserver.wire.NarwhalType;
import mainserver.wire.WireWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Pruebas de Narwhal (mainserver.narwhal): ejemplos en hexadecimal de narwhal.md §13 (copiados tal cual; las pruebas no
 * leen docs/), la regla de orden de Bullshark sobre DAG armados a mano y un clúster de 4 motores en memoria con
 * reinicio desde el WAL y el autor del ancla caído.
 */
public final class NarwhalTests {
    private NarwhalTests() {}

    // narwhal.md §13: la entrada es un MANUAL_ENTRY del kit de maquina-estados.md
    static final String ENTRY = "02001a616e642d31613262336334642d3137333336303030303030303000000000000000010018496e677265736f206d616e75616c20646520707275656261";
    static final String V11 = "0000000000000001010000000000010000003f" + ENTRY;
    static final String V12 = "000000000000000102000000000000";
    static final String V13 = "000000000000000103000000000000";
    static final String D11 = "5f675439833fa2d42befe07e1fe76d118c64ef4914ecb096926729df0afc7f86";
    static final String D12 = "defba6124e2004d6ae059d6de86d1f38683d8034d470f3dbba7422bd140ca162";
    static final String D13 = "735e395c255dc7e0f1f1c30ab25858a847f5aee80c62f1883c4a8589881a1c84";
    static final String V21 = "0000000000000002010003" + "01" + "00000020" + D11 + "02" + "00000020" + D12 + "03" + "00000020"
            + D13 + "00000000";
    static final String D21 = "cdbc6902125efd0d139f7c08f72613299438666505997d18ab4ce96fab6fa5c2";

    public static void run() throws Exception {
        System.out.println("Narwhal (mainserver.narwhal)");
        wire();
        orden();
        cluster();
    }

    // ------------------------------------------------------------------ cable y WAL

    private static void wire() {
        test("vértices y digests de narwhal.md §13", () -> {
            Vertex v11 = Vertex.build(1, 1, List.of(), List.of(unhex(ENTRY)));
            Vertex v12 = Vertex.build(1, 2, List.of(), List.of());
            Vertex v13 = Vertex.build(1, 3, List.of(), List.of());
            Vertex v21 = Vertex.build(2, 1, List.of(v11, v12, v13), List.of());
            eq(V11, hex(v11.raw));
            eq(V12, hex(v12.raw));
            eq(V13, hex(v13.raw));
            eq(V21, hex(v21.raw));
            eq(D11, hex(v11.digest));
            eq(D12, hex(v12.digest));
            eq(D13, hex(v13.digest));
            eq(D21, hex(v21.digest));
        });
        test("decodificar un vértice es exacto", () -> {
            Vertex v = Vertex.decode(unhex(V21));
            eq(2L, v.round);
            eq(1, v.author);
            eq(3, v.parentCount());
            eq(2, v.parentAuthor(1));
            eq(V21, hex(v.raw));
            eq(0, v.entries.size());
            eq(1, Vertex.decode(unhex(V11)).entries.size());
            for (String malo : new String[] {V21 + "00", V21.substring(0, V21.length() - 2), "",
                    "0000000000000000010000" + "00000000" /* ronda 0 */}) {
                boolean fallo = false;
                try {
                    Vertex.decode(unhex(malo));
                } catch (In.Malformed m) {
                    fallo = true;
                }
                check(fallo, "debía fallar: " + malo);
            }
            Dag dag = new Dag(new int[] {1, 2, 3, 4});
            eq(null, dag.validate(Vertex.decode(unhex(V11))));
            eq(null, dag.validate(Vertex.decode(unhex(V21))));
            check(dag.validate(Vertex.build(2, 1, List.of(), List.of())) != null, "ronda 2 sin padres");
            check(dag.validate(Vertex.build(1, 9, List.of(), List.of())) != null, "autor desconocido");
        });
        test("tramas de narwhal.md §13", () -> {
            Vertex v11 = Vertex.decode(unhex(V11));
            eq("00000053d0" + V11, hex(FrameCodec.encode(NarwhalType.VERTEX, v11.raw)));
            eq("0000007fd0" + V21, hex(FrameCodec.encode(NarwhalType.VERTEX, unhex(V21))));
            eq("0000000cd10001000000000000000102", hex(FrameCodec.encode(NarwhalType.FETCH,
                    new WireWriter().u16(1).u64(1).u8(2).toBytes())));
            eq("0000000ad2000000000000000100", hex(FrameCodec.encode(NarwhalType.SYNC_REQ,
                    new WireWriter().u64(1).u8(0).toBytes())));
            eq("0000002cd3" + "00" + "00000002" + "0000000f" + V12 + "0000000f" + V13, hex(FrameCodec.encode(
                    NarwhalType.VERTICES, new WireWriter().u8(0).u32(2).bytes(unhex(V12)).bytes(unhex(V13)).toBytes())));
        });
        test("WAL de narwhal.md §13", () -> {
            eq("444f475700010401000263317b591b8d", hex(Wal.header(4, 1, "c1")));
            eq("00000053" + "01" + V11 + "fa1338c7", hex(Wal.record(1, unhex(V11))));
        });
    }

    // ------------------------------------------------------------------ regla de orden sobre DAG armados a mano

    /** Arma vértices ronda por ronda. {@code ref[r][a]}: los autores de la ronda anterior que referencia (null: no existe). */
    static final class Armador {
        final Dag dag = new Dag(new int[] {1, 2, 3, 4});
        final List<Vertex> todos = new ArrayList<>();
        final Vertex[][] v = new Vertex[10][5];

        /** Crea (sin insertar) el vértice de ronda {@code r}, autor {@code a}, con esos padres y una entrada propia. */
        Vertex crear(int r, int a, int... padres) {
            List<Vertex> ps = new ArrayList<>();
            for (int p : padres) ps.add(v[r - 1][p]);
            Vertex x = Vertex.build(r, a, ps, List.of(("e" + r + "." + a).getBytes(StandardCharsets.UTF_8)));
            v[r][a] = x;
            todos.add(x);
            return x;
        }
    }

    static String secuencia(List<Vertex> l) {
        StringBuilder b = new StringBuilder();
        for (Vertex x : l) b.append(b.length() == 0 ? "" : " ").append(x.round).append('.').append(x.author);
        return b.toString();
    }

    /** Inserta en el orden de creación y junta lo que se va ordenando. */
    static List<Vertex> insertarTodo(Armador ar) {
        List<Vertex> out = new ArrayList<>();
        for (Vertex x : ar.todos) out.addAll(ar.dag.insert(x));
        return out;
    }

    static final int[] TODOS = {1, 2, 3, 4};

    /** Rondas 1 y 2 completas; ronda 3 con una sola referencia al ancla v2.1 (la de v3.2). */
    static Armador anclaConUnSoloVoto(int[] padresDeV42) {
        Armador ar = new Armador();
        for (int a = 1; a <= 4; a++) ar.crear(1, a);
        for (int a = 1; a <= 4; a++) ar.crear(2, a, TODOS);
        ar.crear(3, 1, 2, 3, 4);
        ar.crear(3, 2, 1, 2, 3);
        ar.crear(3, 3, 2, 3, 4);
        ar.crear(3, 4, 2, 3, 4);
        for (int a = 1; a <= 4; a++) ar.crear(4, a, a == 2 ? padresDeV42 : TODOS);
        for (int a = 1; a <= 4; a++) ar.crear(5, a, TODOS);
        return ar;
    }

    private static void orden() {
        test("ancla de la ronda c: autor ids[(c/2 − 1) mod n]", () -> {
            Dag dag = new Dag(new int[] {1, 2, 3, 4});
            eq(1, dag.anchorAuthor(2));
            eq(2, dag.anchorAuthor(4));
            eq(3, dag.anchorAuthor(6));
            eq(4, dag.anchorAuthor(8));
            eq(1, dag.anchorAuthor(10));
            eq(3, dag.q());
            eq(2, dag.d());
            eq(0L, Dag.waveAnchorRound(1));
            eq(4L, Dag.waveAnchorRound(5));
            eq(4L, Dag.waveAnchorRound(4));
        });
        test("el ancla con f + 1 votos se confirma y ordena su historia causal por (ronda, autor)", () -> {
            Armador ar = new Armador();
            for (int a = 1; a <= 4; a++) ar.crear(1, a);
            for (int a = 1; a <= 4; a++) ar.crear(2, a, TODOS);
            for (int a = 1; a <= 4; a++) ar.crear(3, a, TODOS);
            List<Vertex> out = new ArrayList<>();
            for (int i = 0; i < ar.todos.size(); i++) {
                List<Vertex> o = ar.dag.insert(ar.todos.get(i));
                if (!o.isEmpty()) {
                    // se confirma al segundo vértice de la ronda 3 (índice 9 + 1)
                    eq(9, i);
                    out.addAll(o);
                }
            }
            eq("1.1 1.2 1.3 1.4 2.1", secuencia(out));
            eq(2L, ar.dag.lastCommittedRound());
            check(!ar.v[2][2].isOrdered(), "v2.2 no es historia del ancla");
        });
        test("ancla omitida (un solo voto) que luego se ordena por la historia del ancla siguiente", () -> {
            Armador ar = anclaConUnSoloVoto(TODOS);
            List<Vertex> out = new ArrayList<>();
            int i = 0;
            for (Vertex x : ar.todos) {
                List<Vertex> o = ar.dag.insert(x);
                if (x.round <= 4) check(o.isEmpty(), "nada se ordena antes de la ronda 5: " + x);
                out.addAll(o);
                i++;
            }
            // v2.1 tiene 1 voto (v3.2) en la ronda 3; v4.2 tiene 4 en la 5. Orden: historia de v2.1, luego el resto de v4.2.
            eq("1.1 1.2 1.3 1.4 2.1 2.2 2.3 2.4 3.1 3.2 3.3 3.4 4.2", secuencia(out));
            eq(4L, ar.dag.lastCommittedRound());
            check(ar.v[2][1].isOrdered(), "el ancla omitida quedó ordenada");
        });
        test("ancla omitida que no está en la historia de la siguiente: nunca se ordena", () -> {
            Armador ar = anclaConUnSoloVoto(new int[] {1, 3, 4});
            List<Vertex> out = insertarTodo(ar);
            eq("1.1 1.2 1.3 1.4 2.2 2.3 2.4 3.1 3.3 3.4 4.2", secuencia(out));
            check(!ar.v[2][1].isOrdered(), "v2.1 omitida");
            check(!ar.v[3][2].isOrdered(), "v3.2 queda fuera");
        });
        test("autor del ancla caído: no hay ancla en esa ronda y la siguiente ordena todo lo alcanzable", () -> {
            Armador ar = new Armador();
            for (int a = 1; a <= 4; a++) ar.crear(1, a);
            for (int a = 2; a <= 4; a++) ar.crear(2, a, TODOS);
            for (int a = 2; a <= 4; a++) ar.crear(3, a, 2, 3, 4);
            for (int a = 2; a <= 4; a++) ar.crear(4, a, 2, 3, 4);
            for (int a = 2; a <= 4; a++) ar.crear(5, a, 2, 3, 4);
            List<Vertex> out = insertarTodo(ar);
            eq("1.1 1.2 1.3 1.4 2.2 2.3 2.4 3.2 3.3 3.4 4.2", secuencia(out));
            eq(4L, ar.dag.lastCommittedRound());
        });
        test("la secuencia no depende del orden de llegada (200 órdenes topológicos al azar)", () -> {
            Armador ar = new Armador();
            for (int a = 1; a <= 4; a++) ar.crear(1, a);
            for (int r = 2; r <= 7; r++) for (int a = 1; a <= 4; a++) ar.crear(r, a, TODOS);
            String canon = secuencia(insertarTodo(ar));
            // ancla de la ronda 6 confirmada con los votos de la ronda 7
            check(canon.endsWith("6.3"), "última ancla v6.3: " + canon);
            // ancla 2: v2.1; ancla 4: v4.2 (4.1, 4.3 y 4.4 no son su historia); ancla 6: v6.3
            eq("1.1 1.2 1.3 1.4 2.1 2.2 2.3 2.4 3.1 3.2 3.3 3.4 4.2 4.1 4.3 4.4 5.1 5.2 5.3 5.4 6.3", canon);
            Random rnd = new Random(12345);
            for (int k = 0; k < 200; k++) {
                Dag dag = new Dag(new int[] {1, 2, 3, 4});
                List<Vertex> falta = new ArrayList<>(ar.todos);
                // los vértices son objetos propios de cada Dag: se reconstruyen por su codificación
                List<Vertex> out = new ArrayList<>();
                while (!falta.isEmpty()) {
                    List<Vertex> listos = new ArrayList<>();
                    for (Vertex x : falta) if (dag.checkParents(Vertex.decode(x.raw), null) == Dag.Parents.OK) listos.add(x);
                    Vertex x = listos.get(rnd.nextInt(listos.size()));
                    falta.remove(x);
                    out.addAll(dag.insert(Vertex.decode(x.raw)));
                }
                eq(canon, secuencia(out));
            }
        });
        test("un orden de llegada con rondas entrelazadas da la misma secuencia que el orden por rondas", () -> {
            Armador ar = new Armador();
            for (int a = 1; a <= 4; a++) ar.crear(1, a);
            for (int r = 2; r <= 5; r++) for (int a = 1; a <= 4; a++) ar.crear(r, a, TODOS);
            // A: por rondas. B: la ronda 4 y la 5 llegan antes de que se complete la 3 (v3.1 al final).
            String a = secuencia(insertarTodo(ar));
            Dag b = new Dag(new int[] {1, 2, 3, 4});
            List<Vertex> out = new ArrayList<>();
            int[][] orden = {{1, 1}, {1, 2}, {1, 3}, {1, 4}, {2, 1}, {2, 2}, {2, 3}, {2, 4}, {3, 2}, {3, 3}, {3, 4}, {3, 1},
                    {4, 2}, {4, 3}, {4, 4}, {4, 1}, {5, 2}, {5, 3}, {5, 1}, {5, 4}};
            for (int[] o : orden) out.addAll(b.insert(Vertex.decode(ar.v[o[0]][o[1]].raw)));
            eq(a, secuencia(out));
        });
    }

    // ------------------------------------------------------------------ clúster en memoria

    /** 4 motores en el mismo proceso, cada uno con su WAL; las tramas se entregan directo al motor destino. */
    static final class Red {
        final int[] ids = {1, 2, 3, 4};
        final NarwhalEngine[] eng = new NarwhalEngine[5];
        final Wal[] wal = new Wal[5];
        final boolean[] up = new boolean[5];
        final List<List<byte[]>> log = new ArrayList<>();
        final Path dir;
        final ClusterConfig cfg;

        Red(Path dir) throws Exception {
            this.dir = dir;
            Properties p = new Properties();
            for (int i = 1; i <= 4; i++) p.setProperty("node." + i, "127.0.0.1:" + (7000 + i) + ":" + (7100 + i) + ":" + (7200 + i));
            p.setProperty("narwhal.anchor.timeout", "200");
            p.setProperty("narwhal.round.grace", "5");
            p.setProperty("narwhal.sync.interval", "200");
            p.setProperty("narwhal.fetch.interval", "100");
            cfg = ClusterConfig.from(p);
            for (int i = 0; i <= 4; i++) log.add(null);
        }

        PeerTransport transporte(int self) {
            return (peer, type, payload) -> {
                NarwhalEngine e;
                synchronized (this) {
                    if (!up[self] || !up[peer]) return false;
                    e = eng[peer];
                }
                e.onPeerFrame(self, new Frame(type, payload), (t, pl) -> {
                    NarwhalEngine s;
                    synchronized (this) {
                        if (!up[self] || !up[peer]) return;
                        s = eng[self];
                    }
                    s.onPeerFrame(peer, new Frame(t, pl), (t2, p2) -> { });
                });
                return true;
            };
        }

        /** Arranca (o reinicia) el nodo: relee su WAL, reentrega y se activa. Devuelve lo que reentregó. */
        List<byte[]> arrancar(int id) throws Exception {
            Wal w = Wal.open(Wal.pathFor(dir, "t", id, "narwhal"), Wal.NARWHAL, id, "t", s -> { });
            EngineContext ctx = new EngineContext(id, ids, cfg, w, transporte(id), s -> System.out.println("  [" + id + "] " + s));
            NarwhalEngine e = new NarwhalEngine(ctx);
            List<byte[]> entregado = Collections.synchronizedList(new ArrayList<>());
            e.start((index, entry) -> {
                if (index != entregado.size() + 1) throw new IllegalStateException("hueco: " + index);
                entregado.add(entry);
            });
            List<byte[]> replay = new ArrayList<>(entregado);
            synchronized (this) {
                eng[id] = e;
                wal[id] = w;
                log.set(id, entregado);
                up[id] = true;
            }
            e.activate();
            return replay;
        }

        void matar(int id) {
            synchronized (this) {
                up[id] = false;
            }
            eng[id].close();
            // El escritor del WAL aborta el proceso si le cierran el canal a media escritura: se le deja vaciar la cola.
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            wal[id].close();
        }

        void cerrarTodo() {
            for (int i = 1; i <= 4; i++) if (up[i]) matar(i);
        }

        List<String> textos(int id) {
            List<String> out = new ArrayList<>();
            synchronized (log.get(id)) {
                for (byte[] b : log.get(id)) out.add(new String(b, StandardCharsets.UTF_8));
            }
            return out;
        }

        boolean igualesEntreVivos(int esperadas) {
            List<String> ref = null;
            for (int i = 1; i <= 4; i++) {
                if (!up[i]) continue;
                List<String> t = textos(i);
                if (t.size() < esperadas) return false;
                if (ref == null) ref = t;
                else if (!ref.equals(t)) return false;
            }
            return ref != null;
        }
    }

    static void esperar(java.util.function.BooleanSupplier c, long ms, String que) throws Exception {
        long fin = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < fin) {
            if (c.getAsBoolean()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("no se cumplió a tiempo: " + que);
    }

    private static List<CompletableFuture<Long>> proponer(Red red, int desde, int hasta, String prefijo) {
        List<CompletableFuture<Long>> fs = new ArrayList<>();
        for (int i = desde; i < hasta; i++)
            fs.add(red.eng[i % 4 + 1].propose((prefijo + i).getBytes(StandardCharsets.UTF_8)));
        return fs;
    }

    private static void cluster() throws Exception {
        test("clúster en memoria: 4 motores ordenan igual y cada futuro lleva el índice de su entrada", () -> {
            Path dir = Files.createTempDirectory("narwhal-test");
            Red red = new Red(dir);
            try {
                for (int i = 1; i <= 4; i++) red.arrancar(i);
                List<CompletableFuture<Long>> fs = proponer(red, 0, 40, "e");
                for (CompletableFuture<Long> f : fs) f.get(15, TimeUnit.SECONDS);
                esperar(() -> red.igualesEntreVivos(40), 10000, "los 4 con las mismas 40 entradas");
                List<String> ref = red.textos(1);
                eq(40, ref.size());
                for (int i = 0; i < 40; i++) {
                    long idx = fs.get(i).get();
                    eq("e" + i, ref.get((int) idx - 1));
                }
                for (int i = 1; i <= 4; i++) check(red.eng[i].clientLeaderHint() == 0, "sin líder fijo para clientes");
                // STATE_RESP: época = ronda del DAG, rol 2 = autor del ancla de esa ola; todos coinciden en reposo
                esperar(() -> {
                    long r = red.eng[1].state().term;
                    for (int i = 2; i <= 4; i++) if (red.eng[i].state().term != r) return false;
                    return true;
                }, 5000, "misma ronda en los 4");
                int lideres = 0;
                for (int i = 1; i <= 4; i++) {
                    if (red.eng[i].state().role == Role.LEADER) {
                        lideres++;
                        eq(i, red.eng[i].state().leaderId);
                    }
                    eq(40L, red.eng[i].state().commitIndex);
                }
                eq(1, lideres);
            } finally {
                red.cerrarTodo();
            }
        });
        test("reinicio: el nodo reentrega desde el índice 1 lo mismo que ordenó y se pone al día", () -> {
            Path dir = Files.createTempDirectory("narwhal-test");
            Red red = new Red(dir);
            try {
                for (int i = 1; i <= 4; i++) red.arrancar(i);
                for (CompletableFuture<Long> f : proponer(red, 0, 25, "a")) f.get(15, TimeUnit.SECONDS);
                esperar(() -> red.igualesEntreVivos(25), 10000, "25 entradas en los 4");
                List<String> antes = red.textos(2);
                red.matar(2);
                // los otros 3 siguen (q = 3) y ordenan más entradas sin el nodo 2
                List<CompletableFuture<Long>> fs = new ArrayList<>();
                for (int i = 25; i < 40; i++)
                    fs.add(red.eng[new int[] {1, 3, 4}[i % 3]].propose(("a" + i).getBytes(StandardCharsets.UTF_8)));
                for (CompletableFuture<Long> f : fs) f.get(15, TimeUnit.SECONDS);
                List<byte[]> replay = red.arrancar(2);
                // lo releído del WAL es un prefijo de lo que ordenarán todos y contiene lo que ya había entregado
                check(replay.size() >= antes.size(), "reentrega al menos lo anterior: " + replay.size() + " < " + antes.size());
                List<String> rt = new ArrayList<>();
                for (byte[] b : replay) rt.add(new String(b, StandardCharsets.UTF_8));
                eq(antes, rt.subList(0, antes.size()));
                esperar(() -> red.igualesEntreVivos(40), 15000, "el nodo 2 se pone al día: 40 entradas en los 4");
                // y vuelve a ordenar entradas propias
                for (CompletableFuture<Long> f : proponer(red, 40, 48, "a")) f.get(15, TimeUnit.SECONDS);
                esperar(() -> red.igualesEntreVivos(48), 10000, "48 entradas en los 4");
            } finally {
                red.cerrarTodo();
            }
        });
        test("autor del ancla caído: los otros 3 siguen ordenando y el caído se reincorpora", () -> {
            Path dir = Files.createTempDirectory("narwhal-test");
            Red red = new Red(dir);
            try {
                for (int i = 1; i <= 4; i++) red.arrancar(i);
                for (CompletableFuture<Long> f : proponer(red, 0, 12, "b")) f.get(15, TimeUnit.SECONDS);
                esperar(() -> red.igualesEntreVivos(12), 10000, "12 entradas en los 4");
                int autor = red.eng[1].state().leaderId;
                check(autor >= 1 && autor <= 4, "autor del ancla informado: " + autor);
                red.matar(autor);
                List<CompletableFuture<Long>> fs = new ArrayList<>();
                int[] vivos = Arrays.stream(red.ids).filter(x -> x != autor).toArray();
                for (int i = 12; i < 30; i++)
                    fs.add(red.eng[vivos[i % 3]].propose(("b" + i).getBytes(StandardCharsets.UTF_8)));
                for (CompletableFuture<Long> f : fs) f.get(20, TimeUnit.SECONDS);
                esperar(() -> red.igualesEntreVivos(30), 10000, "30 entradas en los 3 vivos");
                red.arrancar(autor);
                esperar(() -> red.igualesEntreVivos(30), 15000, "el autor del ancla vuelve y coincide");
                for (CompletableFuture<Long> f : proponer(red, 30, 36, "b")) f.get(15, TimeUnit.SECONDS);
                esperar(() -> red.igualesEntreVivos(36), 10000, "36 entradas en los 4");
            } finally {
                red.cerrarTodo();
            }
        });
    }
}
