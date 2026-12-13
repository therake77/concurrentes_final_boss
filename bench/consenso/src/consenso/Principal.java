package consenso;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Banco de pruebas de consenso (D-20). Para cada algoritmo y cada carga: lanza (o usa) un clúster, aplica la carga,
 * mide, verifica los historiales y agrega una fila al CSV. Ver {@code LEEME.md} y {@code --ayuda}.
 *
 * <p>Hilos: el principal orquesta; {@link Generador} crea los suyos; el inyector de fallas
 * ({@code inyector-falla}) vive solo durante una corrida con {@code --matar}; el muestreo de CPU y RAM tiene el
 * suyo ({@link Recursos}). No hay estado compartido propio de esta clase.
 */
public final class Principal {
    private Principal() {}

    static final Set<String> CON_VALOR = new HashSet<>(Arrays.asList("algoritmo", "cargas", "conexiones", "ventana",
            "corte-seg", "red", "config", "nodos", "classes", "pids", "cajas", "salida", "datos", "matar", "matar-en",
            "evento-falla", "prop", "jvm", "repeticiones", "verificar-seg", "calentamiento", "estancada-seg",
            "plazo-resp-seg", "analizar-falla", "instancias"));
    static final Set<String> BANDERAS = new HashSet<>(Arrays.asList("local", "conservar-datos", "sin-relanzar", "ayuda"));

    /** Opciones de la línea de comandos: {@code --clave valor} (repetible) y {@code --bandera}. */
    static final class Opciones {
        final Map<String, List<String>> valores = new LinkedHashMap<>();
        final Set<String> banderas = new HashSet<>();

        static Opciones leer(String[] args) {
            Opciones o = new Opciones();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if (!a.startsWith("--")) throw new IllegalArgumentException("argumento inesperado: " + a);
                String k = a.substring(2);
                if (BANDERAS.contains(k)) {
                    o.banderas.add(k);
                } else if (CON_VALOR.contains(k)) {
                    if (i + 1 >= args.length) throw new IllegalArgumentException("falta el valor de " + a);
                    o.valores.computeIfAbsent(k, x -> new ArrayList<>()).add(args[++i]);
                } else {
                    throw new IllegalArgumentException("opción desconocida: " + a + " (usa --ayuda)");
                }
            }
            return o;
        }

        String texto(String k, String porOmision) {
            List<String> v = valores.get(k);
            return v == null ? porOmision : v.get(v.size() - 1);
        }

        long entero(String k, long porOmision) {
            String t = texto(k, null);
            if (t == null) return porOmision;
            try {
                return Long.parseLong(t.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--" + k + " debe ser un entero: " + t);
            }
        }

        double real(String k, double porOmision) {
            String t = texto(k, null);
            if (t == null) return porOmision;
            try {
                return Double.parseDouble(t.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--" + k + " debe ser un número: " + t);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Opciones o;
        try {
            o = Opciones.leer(args);
            if (o.banderas.contains("ayuda") || args.length == 0) {
                System.out.print(AYUDA);
                return;
            }
            if (o.valores.containsKey("analizar-falla")) {
                analizarFalla(o);
                return;
            }
            System.exit(correr(o));
        } catch (IllegalArgumentException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(2);
        }
    }

    // ================================================================= modo análisis de una falla remota

    private static void analizarFalla(Opciones o) throws IOException {
        String ev = o.texto("evento-falla", null);
        if (ev == null) throw new IllegalArgumentException("--analizar-falla necesita --evento-falla");
        long evento = LineaTiempo.instante(ev);
        TreeMap<Long, Long> c = LineaTiempo.leer(Paths.get(o.texto("analizar-falla", null)));
        long r = LineaTiempo.recuperacionMs(c, evento);
        System.out.println("evento de falla:        " + evento + " ms (epoch)");
        System.out.println("tiempo hasta el primer commit posterior: "
                + (r < 0 ? "n/d (no hubo commits después)" : r + " ms (resolución " + LineaTiempo.CUBETA_MS + " ms)"));
        System.out.println("mayor silencio entre commits en toda la línea de tiempo: " + LineaTiempo.silencioMaxMs(c) + " ms");
    }

    // ================================================================= corridas

    private static int correr(Opciones o) throws Exception {
        boolean local = o.valores.containsKey("config") || o.valores.containsKey("nodos") ? false : true;
        if (o.banderas.contains("local")) local = true;
        List<String> algoritmos = Arrays.asList(o.texto("algoritmo", "").split(","));
        if (algoritmos.isEmpty() || algoritmos.get(0).isBlank()) {
            throw new IllegalArgumentException("falta --algoritmo vr|tendermint|narwhal|hotstuff[,…]");
        }
        List<Long> cargas = new ArrayList<>();
        for (String c : o.texto("cargas", "1000").split(",")) cargas.add(carga(c));
        String red = o.texto("red", local ? "loopback" : null);
        if (red == null) throw new IllegalArgumentException("falta --red lan|wifi (D-18: no se mezclan redes en una tabla)");
        red = red.trim().toLowerCase();
        if (red.contains(",") || red.isBlank()) throw new IllegalArgumentException("--red inválido: " + red);

        List<Nodo> remotos = null;
        if (!local) {
            if (algoritmos.size() != 1) {
                throw new IllegalArgumentException("con un clúster ya arrancado solo se mide un algoritmo: el que corre");
            }
            if (o.valores.containsKey("config")) remotos = Nodo.deArchivo(Paths.get(o.texto("config", null)));
            else remotos = Nodo.deLista(o.texto("nodos", null));
        }
        Path base = baseBench();
        Path datosRaiz = base.resolve(o.texto("datos", "data")).normalize();
        Path csv = o.valores.containsKey("salida") ? Paths.get(o.texto("salida", null)) : datosRaiz.resolve("resultados.csv");
        int instancias = (int) o.entero("instancias", 4);
        int conexiones = (int) o.entero("conexiones", 8);
        int ventana = (int) o.entero("ventana", 64);
        int cajas = (int) o.entero("cajas", 1);
        long corteSeg = o.entero("corte-seg", 600);
        int repeticiones = (int) o.entero("repeticiones", 1);
        int calentamiento = (int) o.entero("calentamiento", 0);
        long estancadaSeg = o.entero("estancada-seg", 60);
        long plazoRespSeg = o.entero("plazo-resp-seg", 10);
        long verificarSeg = o.entero("verificar-seg", 30);
        double matarEn = o.real("matar-en", 0.3);
        if (!(matarEn > 0 && matarEn < 1)) throw new IllegalArgumentException("--matar-en debe estar en (0, 1)");
        String matar = o.texto("matar", null);
        String eventoFalla = o.texto("evento-falla", null);
        List<String> extra = o.valores.getOrDefault("prop", Collections.<String>emptyList());
        List<String> jvm = new ArrayList<>();
        if (o.valores.containsKey("jvm")) jvm.addAll(Arrays.asList(o.texto("jvm", "").trim().split("\\s+")));
        Path classes = o.valores.containsKey("classes") ? Paths.get(o.texto("classes", null))
                : base.resolve("../../mainserver-java/build/classes").normalize();
        Map<Integer, Long> pidsExternos = o.valores.containsKey("pids") ? pids(o.texto("pids", "")) : null;
        if (matar != null && !local) {
            throw new IllegalArgumentException("--matar solo mata procesos que el banco lanzó (clúster local); "
                    + "en un clúster remoto mata la consola y aquí se da --evento-falla <epochMs> o se usa --analizar-falla");
        }
        if (local && eventoFalla != null) {
            throw new IllegalArgumentException("--evento-falla es para un clúster remoto; en local usa --matar");
        }

        boolean fallo = false;
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
        for (String alg : algoritmos) {
            for (long carga : cargas) {
                for (int rep = 1; rep <= repeticiones; rep++) {
                    String id = LocalDateTime.now().format(fmt) + "-" + alg + "-" + carga + (repeticiones > 1 ? "-r" + rep : "");
                    Path carpeta = datosRaiz.resolve("corridas").resolve(id);
                    Files.createDirectories(carpeta);
                    System.out.println();
                    System.out.println(">>> " + alg + ", red " + red + ", carga " + carga + (repeticiones > 1 ? ", repetición " + rep : "")
                            + (local ? " (clúster local de " + instancias + " en " + carpeta + ")" : " (clúster remoto)"));
                    ClusterLocal cl = null;
                    try {
                        List<Nodo> nodos;
                        if (local) {
                            cl = ClusterLocal.preparar(alg.trim(), instancias, carpeta, classes, jvm, extra);
                            cl.arrancar();
                            cl.esperarActivas(60_000);
                            nodos = cl.nodos();
                        } else {
                            nodos = remotos;
                        }
                        ParamCorrida pr = new ParamCorrida(nodos, conexiones, ventana, carga, corteSeg * 1_000_000_000L, cajas,
                                plazoRespSeg * 1000, estancadaSeg * 1_000_000_000L);
                        Salida.Fila fila = unaCorrida(alg.trim(), red, pr, cl, carpeta, calentamiento, matar, matarEn,
                                eventoFalla, !o.banderas.contains("sin-relanzar"), verificarSeg, pidsExternos);
                        Salida.agregar(csv, fila);
                        String resumen = Salida.resumen(fila);
                        System.out.print(resumen);
                        Salida.agregarTexto(csv.toAbsolutePath().getParent().resolve("resumen.txt"), resumen + "\n");
                        if (fila.get("verificador").startsWith("FALLA") || fila.get("verificador").equals("sin-converger")) {
                            fallo = true;
                        }
                    } finally {
                        if (cl != null) {
                            cl.close();
                            if (!o.banderas.contains("conservar-datos")) borrar(carpeta.resolve("datos"));
                        }
                    }
                }
            }
        }
        System.out.println();
        System.out.println("resultados en " + csv.toAbsolutePath());
        return fallo ? 1 : 0;
    }

    /** Parámetros de una corrida. */
    record ParamCorrida(List<Nodo> nodos, int conexiones, int ventana, long carga, long corteNs, int cajas,
            long plazoRespuestaMs, long estancadaNs) {}

    private static Salida.Fila unaCorrida(String alg, String red, ParamCorrida pr, ClusterLocal cl, Path carpeta,
            int calentamiento, String matar, double matarEn, String eventoFalla, boolean relanzar, long verificarSeg,
            Map<Integer, Long> pidsExternos) throws Exception {
        List<Nodo> nodos = pr.nodos();
        Generador.Parametros gp = new Generador.Parametros(nodos, pr.conexiones(), pr.ventana(), pr.carga(), pr.corteNs(),
                pr.cajas(), pr.plazoRespuestaMs(), pr.estancadaNs());

        if (calentamiento > 0) {
            System.out.println("   calentamiento: " + calentamiento + " transacciones (no se miden)");
            new Generador(new Generador.Parametros(nodos, pr.conexiones(), pr.ventana(), calentamiento, 120_000_000_000L,
                    pr.cajas(), pr.plazoRespuestaMs(), 30_000_000_000L)).ejecutar();
        }

        List<Verificador.Estado> antes = Verificador.consultarTodos(nodos, 1000);
        Generador gen = new Generador(gp);
        Map<Integer, Long> pids = pidsExternos != null ? pidsExternos : (cl != null ? cl.pids() : null);
        Recursos rec = pids == null || pids.isEmpty() ? null : new Recursos(pids, 1000);
        if (rec != null) {
            gen.alArrancar(rec::iniciar);
            gen.alTerminar(rec::detener);
        }

        // Falla de un evento externo con sello de tiempo (clúster remoto).
        if (eventoFalla != null) {
            long evEpoch = LineaTiempo.instante(eventoFalla);
            long refNs = System.nanoTime() - (System.currentTimeMillis() - evEpoch) * 1_000_000L;
            gen.falla(refNs);
            gen.fallaConfirmada(refNs);
        }

        // Inyector de fallas (clúster local): mata al líder o a un nodo dado cuando se llega a la fracción pedida.
        final int[] muerto = {0};
        final long[] confirmadasAlMatar = {-1};
        Thread inyector = null;
        if (matar != null && cl != null) {
            final ClusterLocal cluster = cl;
            final long umbral = Math.max(1, (long) (pr.carga() * matarEn));
            inyector = new Thread(() -> {
                try {
                    while (gen.confirmadas() < umbral) Thread.sleep(5);
                    int id = matar.equalsIgnoreCase("lider") ? buscarLider(nodos) : Integer.parseInt(matar.trim());
                    confirmadasAlMatar[0] = gen.confirmadas();
                    long t0 = System.nanoTime();
                    gen.falla(t0);
                    cluster.matar(id);
                    gen.fallaConfirmada(System.nanoTime());
                    muerto[0] = id;
                    System.out.println("   >>> nodo " + id + " muerto con " + confirmadasAlMatar[0] + " confirmadas");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException e) {
                    System.err.println("el inyector de fallas falló: " + e);
                }
            }, "inyector-falla");
            inyector.setDaemon(true);
            inyector.start();
        }

        Generador.Resultado res = gen.ejecutar();
        List<Verificador.Estado> despues = Verificador.consultarTodos(nodos, 1000);
        if (inyector != null) inyector.interrupt();

        // Tras la corrida: se relanza el nodo muerto (si se pidió) para ver que se pone al día, y se verifica.
        int esperadas = nodos.size();
        long esperaVerif = verificarSeg * 1000;
        if (muerto[0] != 0) {
            if (relanzar) {
                System.out.println("   relanzo el nodo " + muerto[0] + " (su WAL se reaplica desde el índice 1, D-34)");
                cl.relanzar(muerto[0]);
                esperaVerif = Math.max(esperaVerif, 120_000);
            } else {
                esperadas = nodos.size() - 1;
            }
        }
        Verificador.Resultado ver = Verificador.verificar(nodos, esperadas, esperaVerif);
        System.out.println("   verificador: " + ver.detalle());
        if (rec != null && rec.procesosMedidos() > 0) System.out.println("   recursos: " + rec.detalle());

        // Línea de tiempo de commits (para medir una falla externa después).
        TreeMap<Long, Long> cubetas = LineaTiempo.cubetas(res.inicioEpochMs(), res.inicioNs(), res.acksNs());
        LineaTiempo.escribir(carpeta.resolve("acks.csv"), cubetas);

        return armarFila(alg, red, pr, res, antes, despues, rec, ver, nodos.size(), muerto[0] != 0 || eventoFalla != null,
                Cable.detectionSintetica("bench-00000000-" + System.currentTimeMillis(), 1, 0, pr.cajas()).length);
    }

    /** Arma la fila del CSV con todo lo medido. Pública en el paquete para las pruebas. */
    static Salida.Fila armarFila(String alg, String red, ParamCorrida pr, Generador.Resultado res,
            List<Verificador.Estado> antes, List<Verificador.Estado> despues, Recursos rec, Verificador.Resultado ver,
            int nodos, boolean huboFalla, int bytesEntrada) {
        Salida.Fila f = new Salida.Fila();
        f.set("algoritmo", alg).set("red", red).set("carga", Long.toString(pr.carga()))
                .set("conexiones", Integer.toString(pr.conexiones())).set("ventana", Integer.toString(pr.ventana()))
                .set("confirmadas", Long.toString(res.confirmadas())).set("segundos", Estadisticas.num(res.segundos(), 3))
                .set("cortada", res.corte() == Generador.Corte.NO ? "no" : res.corte() == Generador.Corte.TIEMPO ? "tiempo" : "estancada")
                .set("throughput_cps", Estadisticas.num(res.throughput(), 1));
        double proy = res.proyeccionSegundos();
        f.set("proyeccion_estimada_s", res.corte() == Generador.Corte.TIEMPO ? Estadisticas.num(proy, 1) : "-");
        if (res.confirmadas() > 0) {
            f.set("p50_ms", Estadisticas.num(res.percentilMs(50), 3)).set("p99_ms", Estadisticas.num(res.percentilMs(99), 3));
        }
        double msgs = huboFalla ? Double.NaN : msgsPorCommit(antes, despues);
        f.set("msgs_por_commit", Estadisticas.num(msgs, 2));
        // Los contadores de STATE_RESP cuentan tramas por tipo, no bytes (Counters.java): no se puede dar bytes por commit.
        f.set("bytes_por_commit", Salida.ND);
        if (rec != null && rec.procesosMedidos() > 0) {
            f.set("cpu_pct", Estadisticas.num(rec.cpuPct(), 0)).set("ram_mb", Estadisticas.num(rec.ramMb(), 0));
        }
        f.set("verificador", ver.etiqueta()).set("rechazadas", Long.toString(res.rechazadas()))
                .set("reintentos", Long.toString(res.reintentos())).set("reconexiones", Long.toString(res.reconexiones()))
                .set("silencio_max_ms", Estadisticas.num(res.silencioMaxNs() / 1e6, 1))
                .set("bytes_entrada", Integer.toString(bytesEntrada)).set("nodos", Integer.toString(nodos))
                .set("fecha", LocalDateTime.now().withNano(0).toString());
        if (res.recuperacionNs() >= 0) f.set("recuperacion_ms", Estadisticas.num(res.recuperacionNs() / 1e6, 1));
        return f;
    }

    /**
     * Mensajes por commit: tramas nodo↔nodo enviadas por todas las instancias entre las dos fotos, divididas por lo que
     * avanzó el índice confirmado (el mayor de las instancias). NaN si falta alguna foto o un contador retrocedió
     * (una instancia se reinició). Incluye las tramas que no son de un commit (latidos, almacén) en ese lapso.
     */
    static double msgsPorCommit(List<Verificador.Estado> antes, List<Verificador.Estado> despues) {
        if (antes.size() != despues.size()) return Double.NaN;
        long env = 0;
        long maxA = -1;
        long maxD = -1;
        for (int i = 0; i < antes.size(); i++) {
            Cable.Estado a = antes.get(i).estado();
            Cable.Estado d = despues.get(i).estado();
            if (a == null || d == null) return Double.NaN;
            long de = d.enviadas() - a.enviadas();
            if (de < 0) return Double.NaN;
            env += de;
            maxA = Math.max(maxA, a.confirmado());
            maxD = Math.max(maxD, d.confirmado());
        }
        long commits = maxD - maxA;
        if (commits <= 0) return Double.NaN;
        return (double) env / commits;
    }

    /** Id de la instancia que es líder, primaria o proponente ({@code rol 2}); si ninguna lo dice, la que más votan. */
    static int buscarLider(List<Nodo> nodos) {
        Map<Integer, Integer> votos = new LinkedHashMap<>();
        for (Nodo n : nodos) {
            Cable.Estado e = Verificador.consultar(n, 1000);
            if (e == null) continue;
            if (e.rol() == 2) return n.id();
            if (e.idLider() != 0) votos.merge(e.idLider(), 1, Integer::sum);
        }
        int mejor = nodos.get(0).id();
        int max = 0;
        for (Map.Entry<Integer, Integer> v : votos.entrySet()) {
            if (v.getValue() > max) {
                max = v.getValue();
                mejor = v.getKey();
            }
        }
        return mejor;
    }

    /** {@code 1000}, {@code 10k}, {@code 1m} a número. */
    static long carga(String t) {
        String s = t.trim().toLowerCase();
        long mult = 1;
        if (s.endsWith("k")) {
            mult = 1000;
            s = s.substring(0, s.length() - 1);
        } else if (s.endsWith("m")) {
            mult = 1_000_000;
            s = s.substring(0, s.length() - 1);
        }
        try {
            long v = Long.parseLong(s) * mult;
            if (v < 1 || v > 5_000_000) throw new IllegalArgumentException("carga fuera de rango: " + t);
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("carga inválida: " + t);
        }
    }

    /** {@code 1:1234,2:5678} o {@code 1234,5678} (ids 1, 2, … en orden). */
    static Map<Integer, Long> pids(String t) {
        Map<Integer, Long> m = new LinkedHashMap<>();
        int sig = 1;
        for (String s : t.split(",")) {
            String x = s.trim();
            if (x.isEmpty()) continue;
            try {
                int i = x.indexOf(':');
                if (i < 0) m.put(sig++, Long.parseLong(x));
                else m.put(Integer.parseInt(x.substring(0, i)), Long.parseLong(x.substring(i + 1)));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--pids inválido: " + x);
            }
        }
        return m;
    }

    /** Carpeta del banco ({@code bench/consenso}): el padre de {@code build/} si se corre desde allí. */
    static Path baseBench() {
        try {
            Path p = Paths.get(Principal.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isDirectory(p) && p.getFileName() != null && p.getFileName().toString().equals("build")
                    && p.getParent() != null) {
                return p.getParent();
            }
        } catch (URISyntaxException | RuntimeException e) {
            // se usa la carpeta actual
        }
        return Paths.get("").toAbsolutePath();
    }

    private static void borrar(Path dir) {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    // en Windows un archivo puede seguir tomado un instante; no es grave
                }
            });
        } catch (IOException e) {
            // idem
        }
    }

    static final String AYUDA = String.join("\n",
            "Banco de pruebas de consenso (D-20). Uso: java -cp build consenso.Principal [opciones]",
            "",
            "Qué mide: una DETECTION sintética por transacción, propuesta, confirmada y aplicada (sin IA).",
            "",
            "Qué clúster:",
            "  (por omisión)          lanza 4 instancias locales de ../../mainserver-java/build/classes, cada corrida",
            "                         en su carpeta de datos nueva (D-34). Red: loopback.",
            "  --config <archivo>     usa un clúster ya arrancado: el mismo cluster.properties que reciben las instancias",
            "  --nodos h:p,h:p,...    ídem con una lista de host:puertoClientes (ids 1, 2, … en ese orden)",
            "  --red lan|wifi         etiqueta de la red (obligatoria con un clúster remoto; D-18: no mezclar redes)",
            "  --instancias <n>       instancias del clúster local (4)",
            "  --classes <ruta>       clases compiladas de mainserver-java (../../mainserver-java/build/classes)",
            "  --prop clave=valor     clave extra del cluster.properties local (repetible), p. ej. vr.heartbeat=50",
            "  --jvm \"-Xmx1g\"         opciones de la JVM de las instancias locales",
            "",
            "Qué carga:",
            "  --algoritmo vr[,tendermint,...]   algoritmo(s); se pasa tal cual a --algorithm de las instancias",
            "  --cargas 1000,10000,100k,1m       cargas (por omisión 1000); una corrida por algoritmo y carga",
            "  --conexiones <n> (8)  --ventana <n> (64)   conexiones y SUBMIT sin responder por conexión",
            "  --cajas <1-32> (1)     cajas de cada DETECTION; con 1 el sobre mide 108 B con los ids reales (101 B con el origen del kit, entrada 24)",
            "  --corte-seg <s> (600)  corte duro; si corta, throughput parcial y proyección ESTIMADA (no medida)",
            "  --estancada-seg <s> (60)  corta si no se confirma nada en ese lapso (0 = nunca)",
            "  --calentamiento <n> (0)   transacciones previas que no se miden (JIT)",
            "  --repeticiones <n> (1)",
            "  --plazo-resp-seg <s> (10) sin respuesta con transacciones en vuelo: se reconecta y reenvía",
            "",
            "Recuperación:",
            "  --matar lider|<id>     (local) mata ese nodo con destroyForcibly durante la carga y mide el tiempo hasta",
            "                         el siguiente commit; después lo relanza y verifica (--sin-relanzar para no hacerlo)",
            "  --matar-en <f> (0.3)   fracción de la carga confirmada cuando se mata",
            "  --evento-falla <epochMs|ISO>  (remoto) sello de tiempo de una falla provocada por la consola de despliegue",
            "  --analizar-falla <acks.csv> --evento-falla <…>   mide después, con la línea de tiempo de una corrida",
            "",
            "Resultados y recursos:",
            "  --datos <carpeta> (data)   carpeta de corridas; el CSV va en <datos>/resultados.csv (no entra al zip)",
            "  --salida <archivo.csv>     otro CSV; el resumen se agrega a resumen.txt a su lado",
            "  --pids 1234,5678 | 1:1234,2:5678   PIDs locales de instancias lanzadas aparte, para CPU y RAM",
            "  --conservar-datos          no borra la carpeta de datos (WAL) de cada corrida local",
            "  --verificar-seg <s> (30)   plazo para que las instancias igualen su índice antes de comparar hashes",
            "",
            "Otras herramientas: consenso.LineasCodigo (líneas de código por algoritmo respecto de VR).",
            "Código de salida: 0 bien, 1 si el verificador falla, 2 uso incorrecto.",
            "");
}
