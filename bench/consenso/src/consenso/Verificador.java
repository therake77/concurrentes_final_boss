package consenso;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Consulta de {@code STATE_REQ} a las instancias y verificador de historiales (D-20, como el de Dog): después de
 * una corrida, todas las instancias que lleguen al mismo {@code índiceConfirmado} deben tener el mismo
 * {@code hashHistorial}; si no, la corrida FALLA.
 *
 * <p>Sin estado ni hilos propios: cada consulta abre y cierra su conexión.
 */
public final class Verificador {
    private Verificador() {}

    /** Resultado de una verificación. */
    public enum Veredicto {
        /** Todas las instancias, mismo índice y mismo hash. */
        OK,
        /** Las instancias alcanzables coinciden, pero faltan algunas (caídas a propósito). */
        OK_PARCIAL,
        /** Mismo índice confirmado y hash distinto: los historiales divergen. */
        FALLA,
        /** No se igualaron los índices dentro del plazo; no hay contradicción de hashes, pero tampoco prueba. */
        SIN_CONVERGER
    }

    public record Resultado(Veredicto veredicto, String detalle, List<Estado> estados) {
        public boolean aprobado() {
            return veredicto == Veredicto.OK || veredicto == Veredicto.OK_PARCIAL;
        }

        /** Texto para la columna del CSV. */
        public String etiqueta() {
            return switch (veredicto) {
                case OK -> "OK";
                case OK_PARCIAL -> "OK-parcial";
                case FALLA -> "FALLA";
                case SIN_CONVERGER -> "sin-converger";
            };
        }
    }

    /** Estado de una instancia (o {@code null} si no respondió). */
    public record Estado(Nodo nodo, Cable.Estado estado) {}

    /** Una consulta; {@code null} si no responde dentro de {@code plazoMs}. */
    public static Cable.Estado consultar(Nodo n, int plazoMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(n.host(), n.puertoClientes()), plazoMs);
            s.setSoTimeout(plazoMs);
            s.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            Cable.escribir(s.getOutputStream(), Cable.stateReq());
            s.getOutputStream().flush();
            while (true) {
                Cable.Trama t = Cable.leer(in);
                if (t.tipo() == Cable.STATE_RESP) return Cable.leerEstado(t.carga());
            }
        } catch (IOException e) {
            return null;
        }
    }

    /** Consulta a todas, en serie y rápido; los que no responden quedan con estado {@code null}. */
    public static List<Estado> consultarTodos(List<Nodo> nodos, int plazoMs) {
        List<Estado> v = new ArrayList<>();
        for (Nodo n : nodos) v.add(new Estado(n, consultar(n, plazoMs)));
        return v;
    }

    /**
     * Espera (hasta {@code esperaMs}) a que las instancias alcanzables igualen su índice confirmado y compara los
     * hashes. {@code esperadas}: cuántas instancias deben responder como mínimo (si responden menos,
     * {@code SIN_CONVERGER}); si responden todas las de la lista es {@code OK}, y si faltan algunas que se esperaba
     * que faltaran (una caída a propósito), {@code OK_PARCIAL}.
     */
    public static Resultado verificar(List<Nodo> nodos, int esperadas, long esperaMs) throws InterruptedException {
        long fin = System.nanoTime() + esperaMs * 1_000_000L;
        List<Estado> ult;
        while (true) {
            ult = consultarTodos(nodos, 1000);
            if (convergidas(ult, esperadas)) break;
            if (System.nanoTime() >= fin) break;
            Thread.sleep(200);
        }
        return evaluar(ult, esperadas);
    }

    /** Las alcanzables, al menos {@code esperadas}, comparten el índice confirmado. */
    private static boolean convergidas(List<Estado> v, int esperadas) {
        long idx = -1;
        int vivas = 0;
        for (Estado e : v) {
            if (e.estado() == null) continue;
            vivas++;
            if (idx < 0) idx = e.estado().confirmado();
            else if (idx != e.estado().confirmado()) return false;
        }
        return vivas > 0 && vivas >= esperadas;
    }

    /** Evalúa una foto de estados (público para las pruebas). */
    public static Resultado evaluar(List<Estado> v, int esperadas) {
        Map<Long, List<Estado>> porIndice = new LinkedHashMap<>();
        int vivas = 0;
        for (Estado e : v) {
            if (e.estado() == null) continue;
            vivas++;
            porIndice.computeIfAbsent(e.estado().confirmado(), k -> new ArrayList<>()).add(e);
        }
        if (vivas == 0) return new Resultado(Veredicto.SIN_CONVERGER, "ninguna instancia respondió", v);
        StringBuilder d = new StringBuilder();
        for (Estado e : v) {
            if (d.length() > 0) d.append("; ");
            if (e.estado() == null) {
                d.append("nodo ").append(e.nodo().id()).append(" sin respuesta");
            } else {
                d.append("nodo ").append(e.nodo().id()).append(" confirmado ").append(e.estado().confirmado())
                        .append(" hash ").append(Cable.hex(e.estado().hash()), 0, 12);
            }
        }
        for (Map.Entry<Long, List<Estado>> g : porIndice.entrySet()) {
            String h0 = null;
            for (Estado e : g.getValue()) {
                String h = Cable.hex(e.estado().hash());
                if (h0 == null) h0 = h;
                else if (!h0.equals(h)) {
                    return new Resultado(Veredicto.FALLA,
                            "hashHistorial distinto en el índice " + g.getKey() + ": " + d, v);
                }
            }
        }
        if (porIndice.size() > 1) return new Resultado(Veredicto.SIN_CONVERGER, "índices distintos: " + d, v);
        if (vivas < esperadas) {
            return new Resultado(Veredicto.SIN_CONVERGER, "responden " + vivas + " y se esperaban " + esperadas + ": " + d, v);
        }
        if (vivas < v.size()) {
            return new Resultado(Veredicto.OK_PARCIAL, vivas + " de " + v.size() + " instancias, con el mismo hash: " + d, v);
        }
        return new Resultado(Veredicto.OK, vivas + " instancias con el mismo hash: " + d, v);
    }
}
