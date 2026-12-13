package consola.protocolo;

import java.util.Locale;

/**
 * Contenido de {@code STATE_RESP} (interfaces.md §1.2 = Dog protocolo-cable.md §3.3), sin los contadores por tipo.
 *
 * <p>{@code rol}: 0 seguidor o réplica, 1 candidato, 2 líder (VR: primario; Tendermint: proponente de la ronda;
 * Narwhal: autor del ancla; HotStuff: líder de la vista). {@code epoca}: vista (VR), altura (Tendermint), ronda del
 * DAG (Narwhal) o vista (HotStuff).
 */
public record EstadoNodo(int idNodo, String lenguaje, int algoritmo, String corrida, int estado, int rol, long epoca,
        long ronda, int idLider, long indiceConfirmado, long ultimoIndice, byte[] hashHistorial) {

    public static final int TIPO_STATE_REQ = 0x04, TIPO_STATE_RESP = 0x05;

    public boolean activo() {
        return estado == 1;
    }

    public boolean esLider() {
        return rol == 2;
    }

    public String hashHex() {
        StringBuilder b = new StringBuilder();
        for (byte x : hashHistorial) b.append(String.format(Locale.ROOT, "%02x", x));
        return b.toString();
    }

    public static String nombreAlgoritmo(int a) {
        return switch (a) {
            case 2 -> "vr";
            case 3 -> "tendermint";
            case 4 -> "narwhal";
            case 5 -> "hotstuff";
            default -> "alg" + a;
        };
    }

    /** Decodifica la carga de {@code STATE_RESP}; exige que no sobre ni falte nada. */
    public static EstadoNodo decodificar(byte[] carga) throws ProtocoloException {
        Lec l = new Lec(carga);
        int id = l.u8();
        String lenguaje = l.str();
        int alg = l.u8();
        String corrida = l.str();
        int estado = l.u8();
        int rol = l.u8();
        long epoca = l.u64();
        long ronda = l.u32();
        int lider = l.u8();
        long commit = l.u64();
        long ultimo = l.u64();
        byte[] hash = l.bytes();
        int n = l.u16();
        for (int i = 0; i < n; i++) {
            l.u8();
            l.u64();
            l.u64();
        }
        l.fin();
        return new EstadoNodo(id, lenguaje, alg, corrida, estado, rol, epoca, ronda, lider, commit, ultimo, hash);
    }

    @Override
    public String toString() {
        String h = hashHex();
        return "nodo " + idNodo + " " + nombreAlgoritmo(algoritmo) + " estado " + estado + " rol " + rol + " época "
                + epoca + " líder " + idLider + " confirmado " + indiceConfirmado + " hash "
                + (h.length() > 12 ? h.substring(0, 12) : h);
    }
}
