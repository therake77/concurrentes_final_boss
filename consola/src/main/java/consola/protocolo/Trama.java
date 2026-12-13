package consola.protocolo;

/** Una trama: tipo (u8) y carga. */
public record Trama(int tipo, byte[] carga) {
    public Trama {
        if (tipo < 0 || tipo > 0xFF) throw new IllegalArgumentException("tipo fuera de rango: " + tipo);
    }
}
