package vigia;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import vigia.nucleo.Claves;
import vigia.nucleo.ClienteAlta;
import vigia.nucleo.ClienteRegistros;
import vigia.nucleo.Entradas;
import vigia.nucleo.ErrorRemoto;
import vigia.nucleo.ModeloVigilante;
import vigia.nucleo.SesionVigilante;

/** Registros manuales y alta de personas contra el clúster de desarrollo. */
final class PruebasEscritura {
    private PruebasEscritura() {}

    private static final class Progreso implements ClienteRegistros.Progreso {
        int resueltos;
        final List<String> avisos = new ArrayList<>();

        @Override
        public void resuelto(ClienteRegistros.Registro r) {
            resueltos++;
        }

        @Override
        public void aviso(String texto) {
            avisos.add(texto);
        }
    }

    private static ClienteRegistros cliente(ServidorDesarrollo s) {
        return new ClienteRegistros(s.direcciones(), new Claves("and-0a0b0c0d", 1733600000000L), T.plazosCortos());
    }

    private static List<ClienteRegistros.Registro> lote(ClienteRegistros c, int n) {
        List<ClienteRegistros.Registro> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(c.preparar("registro " + i));
        return l;
    }

    private static void confirmados(ServidorDesarrollo s, List<ClienteRegistros.Registro> lote) {
        Set<Long> indices = new HashSet<>();
        for (ClienteRegistros.Registro r : lote) {
            T.igual(ClienteRegistros.Situacion.CONFIRMADO, r.situacion, "situación de " + r.texto);
            T.cierto(indices.add(r.indice), "índice repetido " + r.indice);
            T.igual(r.entrada, s.entrada(r.indice), "entrada en el log");
        }
        T.igual((long) lote.size(), s.ultimo(), "ni una entrada de más en el log");
    }

    /** Todo lo que llegó con la misma clave son los mismos bytes. */
    private static void reintentosIdenticos(ServidorDesarrollo s) throws Exception {
        Map<Long, byte[]> porSeq = new HashMap<>();
        synchronized (s) {
            for (byte[] e : s.submits) {
                byte[] antes = porSeq.put(Entradas.sobre(e).seq, e);
                if (antes != null) T.igual(antes, e, "el reintento cambió la entrada");
            }
        }
    }

    static void correr() {
        T.caso("un registro y luego un lote de 500", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                ClienteRegistros c = cliente(s);
                Progreso p = new Progreso();
                List<ClienteRegistros.Registro> uno = lote(c, 1);
                c.enviar(uno, p, () -> false);
                confirmados(s, uno);
                T.igual(1L, uno.get(0).seq, "seq desde 1");
                T.igual("and-0a0b0c0d-1733600000000", Entradas.sobre(uno.get(0).entrada).origen, "origen");
                List<ClienteRegistros.Registro> muchos = lote(c, 500);
                c.enviar(muchos, p, () -> false);
                T.igual(501, p.resueltos, "avisos de progreso");
                T.igual(501L, s.ultimo(), "log");
            }
        });

        T.caso("REDIRECT hacia el líder", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                s.lider = 3;
                ClienteRegistros c = cliente(s);
                Progreso p = new Progreso();
                List<ClienteRegistros.Registro> l = lote(c, 100);
                c.enviar(l, p, () -> false);
                confirmados(s, l);
                T.cierto(p.avisos.stream().anyMatch(a -> a.contains("instancia 3")), "avisos " + p.avisos);
            }
        });

        T.caso("cortes tras aplicar: el reintento repite la misma entrada y no duplica", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                ClienteRegistros c = cliente(s);
                s.cortes = 3;
                s.lider = 2;
                List<ClienteRegistros.Registro> l = lote(c, 120);
                c.enviar(l, new Progreso(), () -> false);
                confirmados(s, l);
                reintentosIdenticos(s);
                synchronized (s) {
                    T.cierto(s.submits.size() > 120, "hubo reenvíos: " + s.submits.size());
                }
            }
        });

        T.caso("sin quórum un rato: espera y confirma", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                s.sinQuorum = true;
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(600);
                    } catch (InterruptedException e) {
                        return;
                    }
                    s.sinQuorum = false;
                });
                t.start();
                ClienteRegistros c = cliente(s);
                List<ClienteRegistros.Registro> l = lote(c, 10);
                c.enviar(l, new Progreso(), () -> false);
                confirmados(s, l);
            }
        });

        T.caso("clúster caído: quedan pendientes y se reenvían iguales después", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                ClienteRegistros c = cliente(s);
                List<ClienteRegistros.Registro> l = lote(c, 5);
                for (ServidorDesarrollo.Instancia i : s.instancias) i.matar();
                Progreso p = new Progreso();
                c.enviar(l, p, () -> false);
                T.igual(0, p.resueltos, "nada resuelto");
                for (ClienteRegistros.Registro r : l) T.igual(ClienteRegistros.Situacion.PENDIENTE, r.situacion, "pendiente");
                for (ServidorDesarrollo.Instancia i : s.instancias) i.revivir();
                c.enviar(l, p, () -> false);
                confirmados(s, l);
            }
        });

        T.caso("rechazo definitivo y límite de 500 bytes", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                ClienteRegistros c = cliente(s);
                String largo = String.join("", java.util.Collections.nCopies(251, "ñ"));
                try {
                    c.preparar(largo);
                    throw new AssertionError("aceptó 502 bytes");
                } catch (IllegalArgumentException esperado) {
                    // bien
                }
                ClienteRegistros.Registro malo = new ClienteRegistros.Registro(99, largo,
                        Entradas.manual("and-x-1", 99, largo));
                c.enviar(Arrays.asList(malo), new Progreso(), () -> false);
                T.igual(ClienteRegistros.Situacion.RECHAZADO, malo.situacion, "rechazado");
                T.cierto(malo.error.contains("campo"), "explicación: " + malo.error);
            }
        });

        T.caso("alta: sube las fotos, ENROLL y el vigilante conoce a la persona", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                s.camara(1, "Puerta");
                s.lider = 4;
                ModeloVigilante m = new ModeloVigilante();
                try (SesionVigilante v = new SesionVigilante(s.direcciones(), "and-1", m, T.plazosCortos(), null)) {
                    v.iniciar();
                    T.esperar("conexión", 5000, () -> v.estado().conectado);
                    ClienteAlta a = new ClienteAlta(s.direcciones(), new Claves("and-0a0b0c0d", 5), T.plazosCortos());
                    List<byte[]> fotos = fotos(4);
                    ClienteAlta.Solicitud sol = a.preparar("Carla", fotos);
                    List<String> pasos = new ArrayList<>();
                    ClienteAlta.Resultado r = a.enviar(sol, pasos::add);
                    T.igual(1L, r.personaId, "persona");
                    T.cierto(pasos.get(0).startsWith("Subiendo foto 1 de 4"), "pasos " + pasos);
                    T.igual(4, s.blobs.size(), "fotos en el almacén");
                    s.detectar(1, 1, new Entradas.Caja(1, 1, 50, 50, 1, 0.9f));
                    T.esperar("fila con el nombre nuevo", 3000,
                            () -> !m.filas().isEmpty() && m.filas().get(0).nombre().equals("Carla"));
                    T.cierto(!sol.esReintento("Carla", fotos), "una solicitud confirmada no se reutiliza");
                }
            }
        });

        T.caso("alta: errores 20, 21, 22 y 23 con mensajes claros", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                ClienteAlta a = new ClienteAlta(s.direcciones(), new Claves("and-1", 5), T.plazosCortos());
                int[] codigos = {20, 21, 22, 23};
                String[] nombres = {"sinrostro", "dosrostros", "ilegible", "sinia"};
                String[] claves = {"ningún rostro", "más de un rostro", "no se encontró", "no está disponible"};
                for (int i = 0; i < codigos.length; i++) {
                    try {
                        a.enviar(a.preparar(nombres[i], fotos(3)), x -> { });
                        throw new AssertionError("no falló " + nombres[i]);
                    } catch (ErrorRemoto e) {
                        T.igual(codigos[i], e.codigo, "código");
                        T.cierto(e.getMessage().contains(claves[i]), e.getMessage());
                    }
                }
                T.cierto(s.personas().isEmpty(), "nadie quedó dado de alta");
                // Con 23 se prueba en las demás instancias antes de rendirse.
                synchronized (s) {
                    T.igual(3 + 4, s.altas.size(), "intentos de ENROLL");
                }
            }
        });

        T.caso("alta: 99 sin detector y 34 sin embeddings se explican y no se reintentan en otra instancia", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                ClienteAlta a = new ClienteAlta(s.direcciones(), new Claves("and-1", 5), T.plazosCortos());
                int[] codigos = {99, 99, 34};
                String[] nombres = {"sindetector", "detectorroto", "sinembeddings"};
                String[] claves = {"detector de rostros activo", "no pudo cargar el detector", "modelo de reconocimiento"};
                for (int i = 0; i < codigos.length; i++) {
                    try {
                        a.enviar(a.preparar(nombres[i], fotos(3)), x -> { });
                        throw new AssertionError("no falló " + nombres[i]);
                    } catch (ErrorRemoto e) {
                        T.igual(codigos[i], e.codigo, "código de " + nombres[i]);
                        T.cierto(e.getMessage().contains(claves[i]), e.getMessage());
                        T.cierto(!e.getMessage().contains("Error interno"), "no es un error interno: " + e.getMessage());
                        T.cierto(!e.getMessage().contains("cambió mientras se procesaba"),
                                "no es un cambio de modelo: " + e.getMessage());
                    }
                }
                synchronized (s) {
                    T.igual(3, s.altas.size(), "un ENROLL por intento, sin probar las demás instancias");
                }
            }
        });

        T.caso("alta: sin respuesta, el reintento repite origen y seq y no duplica", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(4, 0)) {
                ClienteAlta a = new ClienteAlta(s.direcciones(), new Claves("and-1", 5), T.plazosCortos());
                ClienteAlta.Solicitud sol = a.preparar("Dora", fotos(3));
                s.cortes = 1;
                ClienteAlta.Resultado r = a.enviar(sol, x -> { });
                T.igual(1L, r.personaId, "persona");
                T.igual(1, s.personas().size(), "una sola");
                synchronized (s) {
                    T.igual(2, s.altas.size(), "dos envíos");
                    T.igual(s.altas.get(0), s.altas.get(1), "idénticos");
                }
            }
        });

        T.caso("alta: tras un 23 el usuario reintenta con la misma clave; con otras fotos, otra", () -> {
            try (ServidorDesarrollo s = new ServidorDesarrollo(2, 0)) {
                Claves claves = new Claves("and-1", 5);
                ClienteAlta a = new ClienteAlta(s.direcciones(), claves, T.plazosCortos());
                List<byte[]> fotos = fotos(3);
                ClienteAlta.Solicitud sol = a.preparar("Eva", fotos);
                s.sinIa = true;
                try {
                    a.enviar(sol, x -> { });
                    throw new AssertionError("no falló");
                } catch (ErrorRemoto e) {
                    T.igual(23, e.codigo, "código");
                }
                T.cierto(sol.esReintento("Eva", fotos), "es reintento");
                T.cierto(!sol.esReintento("Eva", fotos(4)), "otras fotos: no");
                T.cierto(!sol.esReintento("Ema", fotos), "otro nombre: no");
                s.sinIa = false;
                a.enviar(sol, x -> { });
                synchronized (s) {
                    T.igual(s.altas.get(0), s.altas.get(s.altas.size() - 1), "misma entrada");
                }
                // La siguiente entrada del cliente deja sitio para el «seq nuevo» del nodo.
                T.igual(sol.seq + Claves.RESERVA_ALTA, claves.siguiente(), "seq siguiente");
            }
        });

        T.caso("alta: valida nombre y cantidad de fotos antes de enviar", () -> {
            T.cierto(ClienteAlta.revisar("", 3) != null, "sin nombre");
            T.cierto(ClienteAlta.revisar("Ana", 2) != null, "2 fotos");
            T.cierto(ClienteAlta.revisar("Ana", 11) != null, "11 fotos");
            T.cierto(ClienteAlta.revisar(String.join("", java.util.Collections.nCopies(31, "ñ")), 3) != null,
                    "nombre de 62 bytes");
            T.igual(null, ClienteAlta.revisar("Ana", 3), "válido");
            T.igual(null, ClienteAlta.revisar("Ana", 10), "válido");
        });
    }

    static List<byte[]> fotos(int n) {
        List<byte[]> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add(ServidorDesarrollo.frame(1, i, new Entradas.Caja(200, 100, 200, 240, 1, 1f)));
        }
        return l;
    }
}
