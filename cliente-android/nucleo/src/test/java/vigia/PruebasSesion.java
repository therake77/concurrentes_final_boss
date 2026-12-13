package vigia;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import vigia.nucleo.Entradas;
import vigia.nucleo.Fila;
import vigia.nucleo.ModeloVigilante;
import vigia.nucleo.SesionVigilante;

/** El vigilante contra el clúster de desarrollo: carga inicial, tiempo real y fallas. */
final class PruebasSesion {
    private PruebasSesion() {}

    private static Entradas.Caja caja(int persona) {
        return new Entradas.Caja(40, 40, 80, 90, persona, persona == 0 ? 0.1f : 0.9f);
    }

    /** Un clúster con cámaras y personas, y una sesión ya conectada. */
    private static final class Banco implements AutoCloseable {
        final ServidorDesarrollo s;
        final T.Registro r = new T.Registro();
        final ModeloVigilante m = new ModeloVigilante();
        SesionVigilante sesion;
        private final AtomicBoolean emitir = new AtomicBoolean();
        private Thread emisor;
        /** Índices de las detecciones emitidas. */
        final List<Long> detecciones = Collections.synchronizedList(new ArrayList<>());

        Banco() throws Exception {
            s = new ServidorDesarrollo(4, 0);
            s.camara(1, "Puerta");
            s.persona("Ana");
        }

        void conectar() throws Exception {
            sesion = new SesionVigilante(s.direcciones(), "and-00000001", m, T.plazosCortos(), r);
            sesion.iniciar();
            T.esperar("conexión", 5000, () -> sesion.estado().conectado);
        }

        long detectar(int persona) {
            long i = s.detectar(1, System.currentTimeMillis(), caja(persona));
            detecciones.add(i);
            return i;
        }

        /** Emite detecciones y registros sin parar hasta {@link #detener()}. */
        void emitirSinParar() {
            emitir.set(true);
            emisor = new Thread(() -> {
                Random azar = new Random(1);
                while (emitir.get()) {
                    if (azar.nextInt(3) == 0) detectar(azar.nextInt(2));
                    else s.manual("carga");
                    try {
                        Thread.sleep(3);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
            emisor.start();
        }

        void detener() throws InterruptedException {
            emitir.set(false);
            if (emisor != null) emisor.join();
        }

        void alDia() throws InterruptedException {
            T.esperar("ponerse al día", 8000, () -> m.ultimoIndice() == s.ultimo());
        }

        /** Sin huecos, sin repeticiones y exactamente una fila por detección emitida. */
        void sinPerderNiRepetir() {
            r.contiguos();
            List<Long> filas = new ArrayList<>();
            for (Fila f : m.filas()) filas.add(f.indice);
            Collections.reverse(filas);
            T.igual(new ArrayList<>(detecciones), filas, "filas frente a detecciones emitidas");
        }

        int conectado() {
            return sesion.estado().idNodo;
        }

        @Override
        public void close() {
            emitir.set(false);
            if (sesion != null) sesion.close();
            s.close();
        }
    }

    static void correr() {
        T.caso("carga inicial: catálogo, últimos 500 índices y suscripción", () -> {
            try (Banco b = new Banco()) {
                for (int i = 0; i < 700; i++) {
                    if (i % 50 == 0) b.detectar(1);
                    else b.s.manual("viejo " + i);
                }
                b.s.maxPagina = 64; // el historial llega en varias páginas
                b.conectar();
                b.alDia();
                T.igual(b.s.ultimo() - 499, (long) b.r.indices.get(0), "empieza 500 índices atrás");
                b.r.contiguos();
                long desde = b.s.ultimo() - 500;
                long esperadas = b.detecciones.stream().filter(i -> i > desde).count();
                T.igual(esperadas, (long) b.m.filas().size(), "filas del historial");
                T.igual("Ana", b.m.filas().get(0).nombre(), "nombre");
                T.igual("Puerta", b.m.filas().get(0).camara, "cámara");
            }
        });

        T.caso("en vivo: filas nuevas, alta de persona y de cámara", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.detectar(1);
                b.s.persona("Beto");
                b.s.camara(2, "Patio");
                long i = b.s.detectar(2, 123, caja(2), caja(0));
                b.s.lapida();
                b.alDia();
                List<Fila> f = b.m.filas();
                T.igual(3, f.size(), "filas");
                T.igual(i, f.get(0).indice, "índice");
                T.igual("Patio", f.get(0).camara, "cámara nueva");
                List<String> nombres = new ArrayList<>();
                for (Fila x : f) nombres.add(x.nombre());
                Collections.sort(nombres);
                T.igual("[Ana, Beto, desconocido]", nombres.toString(), "nombres");
            }
        });

        T.caso("matar la instancia conectada: sigue con otra sin perder ni repetir", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.emitirSinParar();
                for (int vuelta = 0; vuelta < 3; vuelta++) {
                    Thread.sleep(200);
                    int caida = b.conectado();
                    b.s.instancia(caida).matar();
                    T.esperar("cambio de instancia", 5000,
                            () -> b.sesion.estado().conectado && b.conectado() != caida);
                    b.s.instancia(caida).revivir();
                }
                Thread.sleep(200);
                b.detener();
                b.alDia();
                b.sinPerderNiRepetir();
                T.cierto(b.r.indices.size() > 50, "hubo carga: " + b.r.indices.size());
            }
        });

        T.caso("instancia muda sin cerrar el socket: cambia por silencio", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.emitirSinParar();
                Thread.sleep(200);
                int muda = b.conectado();
                long antes = System.nanoTime();
                b.s.instancia(muda).callar();
                T.esperar("cambio de instancia", 6000, () -> b.sesion.estado().conectado && b.conectado() != muda);
                long ms = (System.nanoTime() - antes) / 1_000_000;
                T.cierto(ms >= 500 && ms < 4000, "tardó " + ms + " ms");
                Thread.sleep(200);
                b.detener();
                b.alDia();
                b.sinPerderNiRepetir();
                T.cierto(b.r.estados.stream().anyMatch(e -> e.contains("no responde")), "motivo: " + b.r.estados);
            }
        });

        T.caso("instancia muda desde el principio: se salta al conectar", () -> {
            try (Banco b = new Banco()) {
                b.s.instancia(1).callar();
                b.detectar(1);
                b.conectar();
                T.cierto(b.conectado() != 1, "conectó con la muda");
                b.alDia();
                b.sinPerderNiRepetir();
            }
        });

        T.caso("instancia atascada que sigue contestando PING: el sondeo la detecta", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.detectar(1);
                b.alDia();
                int atascada = b.conectado();
                b.s.instancia(atascada).atascar();
                b.detectar(0);
                b.s.manual("solo la ven las demás");
                T.esperar("cambio de instancia", 8000,
                        () -> b.sesion.estado().conectado && b.conectado() != atascada);
                b.alDia();
                b.sinPerderNiRepetir();
                T.cierto(b.r.estados.stream().anyMatch(e -> e.contains("atrás")), "motivo: " + b.r.estados);
            }
        });

        T.caso("sin carga no cambia de instancia", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                int antes = b.conectado();
                Thread.sleep(2500);
                T.cierto(b.sesion.estado().conectado, "sigue conectado");
                T.igual(antes, b.conectado(), "misma instancia");
                T.igual(1, b.s.instancia(antes).conexionesAceptadas >= 1 ? 1 : 0, "conectó");
                T.cierto(b.r.estados.stream().filter(e -> e.startsWith("conectado")).count() == 1, "una sola conexión: "
                        + b.r.estados);
            }
        });

        T.caso("todas caídas y luego vuelven: reanuda donde quedó", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.detectar(1);
                b.alDia();
                for (ServidorDesarrollo.Instancia i : b.s.instancias) i.matar();
                T.esperar("desconexión", 3000, () -> !b.sesion.estado().conectado);
                b.detectar(0);
                b.detectar(1);
                Thread.sleep(400);
                T.igual(1, b.m.filas().size(), "la tabla se conserva sin conexión");
                b.s.instancia(3).revivir();
                T.esperar("reconexión", 5000, () -> b.sesion.estado().conectado);
                b.alDia();
                b.sinPerderNiRepetir();
            }
        });

        T.caso("ERROR 13: brecha grande se recupera con HISTORY_REQ sin perder filas", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.detectar(1);
                b.alDia();
                for (ServidorDesarrollo.Instancia i : b.s.instancias) i.matar();
                b.s.maxBrecha = 50;
                b.s.maxPagina = 40;
                for (int i = 0; i < 400; i++) {
                    if (i % 20 == 0) b.detectar(i % 40 == 0 ? 1 : 0);
                    else b.s.manual("hueco");
                }
                for (ServidorDesarrollo.Instancia i : b.s.instancias) i.revivir();
                T.esperar("reconexión", 8000, () -> b.sesion.estado().conectado);
                b.alDia();
                b.sinPerderNiRepetir();
                T.cierto(b.r.estados.stream().anyMatch(e -> e.startsWith("poniéndose al día")), "pasó por ERROR 13");
            }
        });

        T.caso("otra corrida del clúster: descarta la tabla y carga la nueva", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                for (int i = 0; i < 5; i++) b.detectar(1);
                b.alDia();
                try (ServidorDesarrollo nuevo = new ServidorDesarrollo(4, 0)) {
                    nuevo.corrida = "otra";
                    // Mismos puertos: se apaga el viejo y el nuevo ocupa su lugar.
                    for (int i = 0; i < 4; i++) {
                        ServidorDesarrollo.Instancia vieja = b.s.instancias.get(i);
                        ServidorDesarrollo.Instancia n = nuevo.instancias.get(i);
                        n.matar();
                        vieja.matar();
                        n.puertoClientes = vieja.puertoClientes;
                        n.puertoArchivos = vieja.puertoArchivos;
                    }
                    nuevo.camara(1, "Sala");
                    nuevo.detectar(1, 5, caja(0));
                    for (ServidorDesarrollo.Instancia i : nuevo.instancias) i.revivir();
                    T.esperar("nueva corrida", 8000, () -> b.m.corrida().equals("otra") && b.sesion.estado().conectado);
                    T.esperar("filas de la corrida nueva", 3000, () -> b.m.filas().size() == 1);
                    T.igual("Sala", b.m.filas().get(0).camara, "cámara de la corrida nueva");
                }
            }
        });

        T.caso("lista incompleta: aprende las demás instancias del CLIENT_WELCOME", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                T.Registro r = new T.Registro();
                ModeloVigilante m = new ModeloVigilante();
                try (SesionVigilante sesion = new SesionVigilante(s.direcciones().subList(0, 1), "and-2", m,
                        T.plazosCortos(), r)) {
                    sesion.iniciar();
                    T.esperar("conexión", 5000, () -> sesion.estado().conectado);
                    s.instancia(1).matar();
                    T.esperar("cambio", 5000, () -> sesion.estado().conectado && sesion.estado().idNodo != 1);
                }
            }
        });

        T.caso("recargar vuelve a leer catálogo e historial", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.detectar(1);
                b.alDia();
                int vistos = b.r.indices.size();
                b.sesion.recargar();
                T.esperar("recarga", 5000, () -> b.r.indices.size() >= 2 * vistos && b.sesion.estado().conectado);
                T.igual(1, b.m.filas().size(), "sin filas repetidas");
            }
        });

        T.caso("cerrar termina los hilos", () -> {
            try (Banco b = new Banco()) {
                b.conectar();
                b.sesion.close();
                T.esperar("hilos", 3000, () -> Thread.getAllStackTraces().keySet().stream()
                        .noneMatch(t -> t.getName().equals("vigia-sesion") && t.isAlive()));
            }
        });
    }
}
