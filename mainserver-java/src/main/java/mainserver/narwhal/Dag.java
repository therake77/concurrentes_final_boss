package mainserver.narwhal;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/**
 * El DAG de vértices y la regla de orden de Bullshark (versión parcialmente síncrona, docs/narwhal.md §5.4). Sin red ni
 * disco: dado el mismo conjunto de vértices, cualquier orden de inserción válido produce la misma secuencia ordenada.
 *
 * <p><b>Hilos:</b> ninguno propio; no es seguro entre hilos. {@link NarwhalEngine} lo toca solo desde su hilo de
 * eventos; las pruebas lo usan desde un solo hilo.
 *
 * <p>Reglas:
 * <ul>
 *   <li>Un vértice solo se inserta cuando todos sus padres ya están (y con el digest que declara).</li>
 *   <li>Rondas pares ≥ 2 son rondas de ancla; el autor del ancla de la ronda {@code c} es
 *       {@code ids[(c/2 − 1) mod n]}.</li>
 *   <li>El ancla de {@code c} se confirma al ver {@code d = f + 1} vértices de la ronda {@code c + 1} que la
 *       referencian. Entonces se ordena su historia causal; antes, las anclas anteriores (aún sin confirmar) que
 *       estén en esa historia, de la más vieja a la más nueva.</li>
 *   <li>Dentro de lo que se ordena a la vez: por (ronda, autor) crecientes. Es un orden topológico porque los padres
 *       están en una ronda menor.</li>
 * </ul>
 */
public final class Dag {
    /** Resultado de {@link #checkParents}. */
    public enum Parents { OK, MISSING, MISMATCH }

    private static final class Round {
        final Vertex[] v;
        int count;

        Round(int n) {
            v = new Vertex[n];
        }
    }

    private final int[] ids;
    private final int n, f, q, d;
    private final int[] idx = new int[256];
    private final ArrayList<Round> rounds = new ArrayList<>();      // índice = ronda − 1
    private final TreeSet<Vertex> pending = new TreeSet<>(Comparator.<Vertex>comparingLong(v -> v.round)
            .thenComparingInt(v -> v.author));
    private long highQ, maxRound, lastCommitted;
    private int gen;

    /** {@code ids}: los ids de los nodos, ordenados de menor a mayor. */
    public Dag(int[] ids) {
        this.ids = ids.clone();
        this.n = ids.length;
        this.f = (n - 1) / 3;
        this.q = n - f;
        this.d = f + 1;
        Arrays.fill(idx, -1);
        for (int i = 0; i < n; i++) idx[ids[i]] = i;
    }

    public int n() {
        return n;
    }

    public int f() {
        return f;
    }

    /** Quórum de padres y de ronda: {@code n − f} (3 de 4). */
    public int q() {
        return q;
    }

    /** Umbral de confirmación de un ancla: {@code f + 1} (2 de 4). */
    public int d() {
        return d;
    }

    public boolean knownAuthor(int a) {
        return a >= 0 && a < 256 && idx[a] >= 0;
    }

    public static boolean isAnchorRound(long round) {
        return round >= 2 && (round & 1) == 0;
    }

    /** Autor del ancla de la ronda par {@code round ≥ 2}. */
    public int anchorAuthor(long round) {
        return ids[(int) (((round / 2) - 1) % n)];
    }

    /** La ronda de ancla de la ola a la que pertenece {@code round} (la par menor o igual), o 0 si no hay (ronda 1). */
    public static long waveAnchorRound(long round) {
        return round >= 2 ? round & ~1L : 0;
    }

    public long highQ() {
        return highQ;
    }

    public long maxRound() {
        return maxRound;
    }

    /** Ronda del último ancla confirmada (0 si ninguna). */
    public long lastCommittedRound() {
        return lastCommitted;
    }

    public Vertex get(long round, int author) {
        if (round < 1 || round > rounds.size() || !knownAuthor(author)) return null;
        return rounds.get((int) (round - 1)).v[idx[author]];
    }

    public int count(long round) {
        return round < 1 || round > rounds.size() ? 0 : rounds.get((int) (round - 1)).count;
    }

    /** Los vértices de la ronda, por autor creciente. */
    public List<Vertex> vertices(long round) {
        List<Vertex> out = new ArrayList<>();
        if (round < 1 || round > rounds.size()) return out;
        for (Vertex v : rounds.get((int) (round - 1)).v) if (v != null) out.add(v);
        return out;
    }

    /** Vértices con entradas aún sin ordenar, por (ronda, autor). Lo modifica solo {@link Dag}. */
    public TreeSet<Vertex> pending() {
        return pending;
    }

    /**
     * Quita de {@link #pending} los vértices de ronda ≤ {@code round} (se dejan de esperar: su autor debe reincluir las
     * entradas) y los devuelve.
     */
    public List<Vertex> abandonUpTo(long round) {
        List<Vertex> out = new ArrayList<>();
        while (!pending.isEmpty() && pending.first().round <= round) out.add(pending.pollFirst());
        return out;
    }

    /** Motivo por el que el vértice no es válido, o {@code null}. */
    public String validate(Vertex v) {
        if (!knownAuthor(v.author)) return "autor desconocido " + v.author;
        if (v.raw.length > Vertex.MAX_BYTES) return "vértice demasiado grande";
        if (v.round == 1) {
            if (v.parentCount() != 0) return "la ronda 1 no lleva padres";
        } else {
            if (v.parentCount() < q || v.parentCount() > n) return "padres: " + v.parentCount();
            int prev = -1;
            for (int i = 0; i < v.parentCount(); i++) {
                int a = v.parentAuthor(i);
                if (!knownAuthor(a) || a <= prev) return "padres desordenados o desconocidos";
                prev = a;
            }
        }
        for (byte[] e : v.entries) if (e.length < 1 || e.length > Vertex.MAX_ENTRY) return "entrada de " + e.length + " B";
        return null;
    }

    /** ¿Están los padres? Los que faltan se agregan a {@code missing} como {@code {ronda, autor}} (puede ser null). */
    public Parents checkParents(Vertex v, List<long[]> missing) {
        Parents r = Parents.OK;
        for (int i = 0; i < v.parentCount(); i++) {
            Vertex p = get(v.round - 1, v.parentAuthor(i));
            if (p == null) {
                if (missing != null) missing.add(new long[] {v.round - 1, v.parentAuthor(i)});
                r = Parents.MISSING;
            } else if (!Arrays.equals(p.digest, v.parentDigest(i))) {
                return Parents.MISMATCH;
            }
        }
        return r;
    }

    /**
     * Inserta un vértice válido, con padres presentes y que no esté ya. Devuelve los vértices que esta inserción
     * ordena (vacío casi siempre), en el orden de la secuencia.
     */
    public List<Vertex> insert(Vertex v) {
        if (v.round > rounds.size() + 1) throw new IllegalStateException("ronda " + v.round + " con huecos");
        while (rounds.size() < v.round) rounds.add(new Round(n));
        Round r = rounds.get((int) (v.round - 1));
        int ai = idx[v.author];
        if (r.v[ai] != null) throw new IllegalStateException("vértice repetido " + v);
        Vertex[] ps = new Vertex[v.parentCount()];
        for (int i = 0; i < ps.length; i++) {
            Vertex p = get(v.round - 1, v.parentAuthor(i));
            if (p == null || !Arrays.equals(p.digest, v.parentDigest(i)))
                throw new IllegalStateException("padres de " + v + " ausentes o distintos");
            ps[i] = p;
        }
        v.parents = ps;
        r.v[ai] = v;
        r.count++;
        if (r.count == q && v.round > highQ) highQ = v.round;
        if (v.round > maxRound) maxRound = v.round;
        if (!v.entries.isEmpty()) pending.add(v);
        long c = v.round - 1;
        if (isAnchorRound(c) && c > lastCommitted) {
            Vertex a = get(c, anchorAuthor(c));
            if (a != null && supporters(a) >= d) return commit(a);
        }
        return new ArrayList<>();
    }

    /** Cuántos vértices de la ronda siguiente referencian al ancla. */
    int supporters(Vertex a) {
        if (a.round + 1 > rounds.size()) return 0;
        int s = 0;
        for (Vertex w : rounds.get((int) a.round).v) if (w != null && w.hasParentAuthor(a.author)) s++;
        return s;
    }

    private List<Vertex> commit(Vertex anchor) {
        ArrayDeque<Vertex> stack = new ArrayDeque<>();
        stack.push(anchor);
        Vertex cur = anchor;
        for (long r = anchor.round - 2; r > lastCommitted && r >= 2; r -= 2) {
            Vertex x = get(r, anchorAuthor(r));
            if (x != null && !x.ordered && reaches(cur, x)) {
                stack.push(x);
                cur = x;
            }
        }
        lastCommitted = anchor.round;
        List<Vertex> out = new ArrayList<>();
        while (!stack.isEmpty()) history(stack.pop(), out);
        return out;
    }

    /** ¿{@code to} está en la historia causal de {@code from}? Solo se recorre lo que aún no está ordenado. */
    boolean reaches(Vertex from, Vertex to) {
        if (from == to) return true;
        int g = ++gen;
        ArrayDeque<Vertex> st = new ArrayDeque<>();
        st.push(from);
        from.mark = g;
        while (!st.isEmpty()) {
            Vertex v = st.pop();
            for (Vertex p : v.parents) {
                if (p == to) return true;
                if (p.round > to.round && !p.ordered && p.mark != g) {
                    p.mark = g;
                    st.push(p);
                }
            }
        }
        return false;
    }

    /** Ordena la historia de {@code x} que aún no estaba ordenada, por (ronda, autor). */
    private void history(Vertex x, List<Vertex> out) {
        int g = ++gen;
        List<Vertex> hist = new ArrayList<>();
        ArrayDeque<Vertex> st = new ArrayDeque<>();
        x.mark = g;
        st.push(x);
        while (!st.isEmpty()) {
            Vertex v = st.pop();
            hist.add(v);
            for (Vertex p : v.parents) {
                if (!p.ordered && p.mark != g) {
                    p.mark = g;
                    st.push(p);
                }
            }
        }
        hist.sort(Comparator.<Vertex>comparingLong(v -> v.round).thenComparingInt(v -> v.author));
        for (Vertex v : hist) {
            v.ordered = true;
            if (!v.entries.isEmpty()) pending.remove(v);
            out.add(v);
        }
    }
}
