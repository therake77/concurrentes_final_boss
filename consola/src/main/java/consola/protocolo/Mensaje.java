package consola.protocolo;

import java.util.ArrayList;
import java.util.List;

/**
 * Mensajes agente ↔ consola (interfaces.md §9, tipos {@code 0xC0–0xC9}) más el {@code ERROR} general
 * ({@code 0x01}, §1.2). Cada registro sabe codificar su carga; {@link #decodificar(Trama)} la lee de forma estricta.
 *
 * <p>Extensiones propias de la herramienta (no están en §9, ver LEEME.md): {@code AG_OK} con {@code reqId 0} es la
 * bienvenida de la consola tras un {@code AG_HELLO} válido; los códigos de {@code ERROR} 41–45 son de la herramienta.
 */
public sealed interface Mensaje {
    int AG_HELLO = 0xC0, AG_START = 0xC1, AG_KILL = 0xC2, AG_STOP = 0xC3, AG_RESTART = 0xC4, AG_STATUS = 0xC5,
            AG_STATUS_RESP = 0xC6, AG_LOGS = 0xC7, AG_LOGS_RESP = 0xC8, AG_OK = 0xC9, ERROR = 0x01;

    int tipo();

    byte[] carga();

    /** El {@code reqId} del mensaje, o 0 si no lleva. */
    default long reqId() {
        return 0;
    }

    default Trama aTrama() {
        return new Trama(tipo(), carga());
    }

    // ------------------------------------------------------------------------------------------ mensajes

    /** {@code 0xC0}: {@code str idPc, str so, str token, u16 n, n × str rol}. */
    record Hello(String idPc, String so, String token, List<String> roles) implements Mensaje {
        public int tipo() {
            return AG_HELLO;
        }

        public byte[] carga() {
            Esc e = new Esc().str(idPc).str(so).str(token).u16(roles.size());
            for (String r : roles) e.str(r);
            return e.aBytes();
        }
    }

    /** {@code 0xC1}: {@code u64 reqId, str rol, str algoritmo, str corrida, u16 n, n × str argumento}. */
    record Start(long reqId, String rol, String algoritmo, String corrida, List<String> args) implements Mensaje {
        public int tipo() {
            return AG_START;
        }

        public byte[] carga() {
            Esc e = new Esc().u64(reqId).str(rol).str(algoritmo).str(corrida).u16(args.size());
            for (String a : args) e.str(a);
            return e.aBytes();
        }
    }

    /** {@code 0xC2}: {@code u64 reqId, str rol}; abrupto. */
    record Kill(long reqId, String rol) implements Mensaje {
        public int tipo() {
            return AG_KILL;
        }

        public byte[] carga() {
            return new Esc().u64(reqId).str(rol).aBytes();
        }
    }

    /** {@code 0xC3}: {@code u64 reqId, str rol}; con gracia. */
    record Stop(long reqId, String rol) implements Mensaje {
        public int tipo() {
            return AG_STOP;
        }

        public byte[] carga() {
            return new Esc().u64(reqId).str(rol).aBytes();
        }
    }

    /** {@code 0xC4}: {@code u64 reqId, str rol}. */
    record Restart(long reqId, String rol) implements Mensaje {
        public int tipo() {
            return AG_RESTART;
        }

        public byte[] carga() {
            return new Esc().u64(reqId).str(rol).aBytes();
        }
    }

    /** {@code 0xC5}: {@code u64 reqId}. */
    record Status(long reqId) implements Mensaje {
        public int tipo() {
            return AG_STATUS;
        }

        public byte[] carga() {
            return new Esc().u64(reqId).aBytes();
        }
    }

    /** Una fila de {@code AG_STATUS_RESP}: {@code str rol, u64 pid, u64 segundos, f32 cpu, u64 ramBytes}. */
    record Proc(String rol, long pid, long segundos, float cpu, long ramBytes) {
        /** Convención de la herramienta: {@code pid 0} = el rol se inició alguna vez y ya no corre. */
        public boolean corriendo() {
            return pid != 0;
        }
    }

    /** {@code 0xC6}: {@code u64 reqId, u16 n, n × Proc}. */
    record StatusResp(long reqId, List<Proc> procesos) implements Mensaje {
        public int tipo() {
            return AG_STATUS_RESP;
        }

        public byte[] carga() {
            Esc e = new Esc().u64(reqId).u16(procesos.size());
            for (Proc p : procesos) e.str(p.rol()).u64(p.pid()).u64(p.segundos()).f32(p.cpu()).u64(p.ramBytes());
            return e.aBytes();
        }
    }

    /** {@code 0xC7}: {@code u64 reqId, str rol, u32 líneas}. */
    record Logs(long reqId, String rol, long lineas) implements Mensaje {
        public int tipo() {
            return AG_LOGS;
        }

        public byte[] carga() {
            return new Esc().u64(reqId).str(rol).u32(lineas).aBytes();
        }
    }

    /** {@code 0xC8}: {@code u64 reqId, u32 n, n × str línea}. */
    record LogsResp(long reqId, List<String> lineas) implements Mensaje {
        public int tipo() {
            return AG_LOGS_RESP;
        }

        public byte[] carga() {
            Esc e = new Esc().u64(reqId).u32(lineas.size());
            for (String l : lineas) e.str(l);
            return e.aBytes();
        }
    }

    /** {@code 0xC9}: {@code u64 reqId}. */
    record Ok(long reqId) implements Mensaje {
        public int tipo() {
            return AG_OK;
        }

        public byte[] carga() {
            return new Esc().u64(reqId).aBytes();
        }
    }

    /** {@code 0x01}: {@code u16 código, u64 reqId, str mensaje}. */
    record Error(int codigo, long reqId, String mensaje) implements Mensaje {
        /** Petición mal formada (§1.2). */
        public static final int MAL_FORMADA = 1;
        /** El rol no está en la lista blanca del agente. */
        public static final int ROL_NO_PERMITIDO = 41;
        /** Token inválido en el {@code AG_HELLO}. */
        public static final int TOKEN_INVALIDO = 42;
        /** El rol ya está en ejecución. */
        public static final int YA_EN_EJECUCION = 43;
        /** El rol no está en ejecución (o nunca se inició). */
        public static final int NO_EN_EJECUCION = 44;
        /** No se pudo lanzar el proceso, o murió al arrancar. */
        public static final int FALLO_LANZAR = 45;
        public static final int INTERNO = 99;

        public int tipo() {
            return ERROR;
        }

        public byte[] carga() {
            return new Esc().u16(codigo).u64(reqId).str(mensaje).aBytes();
        }
    }

    // ------------------------------------------------------------------------------------------ decodificación

    /**
     * Decodifica una trama. Tipo desconocido: {@code null} (interfaces.md §1: se ignora). Carga mal formada o con
     * bytes sobrantes: {@link ProtocoloException}.
     */
    static Mensaje decodificar(Trama t) throws ProtocoloException {
        Lec l = new Lec(t.carga());
        Mensaje m;
        switch (t.tipo()) {
            case AG_HELLO -> {
                String id = l.str(), so = l.str(), token = l.str();
                m = new Hello(id, so, token, lista(l, l.u16()));
            }
            case AG_START -> {
                long req = l.u64();
                String rol = l.str(), alg = l.str(), corrida = l.str();
                m = new Start(req, rol, alg, corrida, lista(l, l.u16()));
            }
            case AG_KILL -> m = new Kill(l.u64(), l.str());
            case AG_STOP -> m = new Stop(l.u64(), l.str());
            case AG_RESTART -> m = new Restart(l.u64(), l.str());
            case AG_STATUS -> m = new Status(l.u64());
            case AG_STATUS_RESP -> {
                long req = l.u64();
                int n = l.u16();
                List<Proc> ps = new ArrayList<>();
                for (int i = 0; i < n; i++) ps.add(new Proc(l.str(), l.u64(), l.u64(), l.f32(), l.u64()));
                m = new StatusResp(req, ps);
            }
            case AG_LOGS -> m = new Logs(l.u64(), l.str(), l.u32());
            case AG_LOGS_RESP -> {
                long req = l.u64();
                long n = l.u32();
                if (n > l.restantes() / 2) throw new ProtocoloException("n de líneas absurdo: " + n);
                m = new LogsResp(req, lista(l, (int) n));
            }
            case AG_OK -> m = new Ok(l.u64());
            case ERROR -> m = new Error(l.u16(), l.u64(), l.str());
            default -> {
                return null;
            }
        }
        l.fin();
        return m;
    }

    private static List<String> lista(Lec l, int n) throws ProtocoloException {
        List<String> out = new ArrayList<>(Math.min(n, 64));
        for (int i = 0; i < n; i++) out.add(l.str());
        return out;
    }

    /** El {@code reqId} de una petición mal formada, si se alcanza a leer (los 8 primeros bytes), o 0. */
    static long reqIdDe(Trama t) {
        if (t.carga().length < 8 || t.tipo() < AG_START || t.tipo() > AG_LOGS || t.tipo() == AG_STATUS_RESP) return 0;
        try {
            return new Lec(t.carga()).u64();
        } catch (ProtocoloException e) {
            return 0;
        }
    }
}
