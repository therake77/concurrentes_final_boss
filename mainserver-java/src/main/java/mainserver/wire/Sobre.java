package mainserver.wire;

import mainserver.node.In;

/**
 * Sobre común de las entradas del log (interfaces.md §4): {@code u8 tipoEntrada | str origen | u64 seq | cuerpo}.
 * {@code origen + seq} es la clave de idempotencia.
 *
 * <p>PROVISIONAL: §4 todavía es borrador. Aquí el cuerpo es el resto de los bytes, sin prefijo de largo, porque §4
 * no le pone uno. Los tipos de entrada y su cuerpo no se interpretan hasta que se congele §4 y exista
 * {@code maquina-estados.md}.
 */
public record Sobre(int tipo, String origen, long seq, byte[] cuerpo) {

    public byte[] codificar() {
        return new WireWriter().u8(tipo).str(origen).u64(seq).raw(cuerpo).toBytes();
    }

    /** Sobre exacto: {@code null} si está truncado o {@code origen} no es UTF-8 válido. */
    public static Sobre decodificar(byte[] bytes) {
        try {
            In in = new In(bytes);
            int tipo = in.u8();
            String origen = in.str();
            long seq = in.u64();
            byte[] cuerpo = in.raw(in.remaining());
            return new Sobre(tipo, origen, seq, cuerpo);
        } catch (In.Malformed m) {
            return null;
        }
    }
}
