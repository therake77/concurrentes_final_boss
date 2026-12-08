package mainserver.wire;

import java.util.Arrays;

/** Una trama: tipo (1 byte) y carga. Inmutable en la práctica (no modificar {@code payload}). */
public final class Frame {
    public final int type;
    public final byte[] payload;

    public Frame(int type, byte[] payload) {
        if (type < 0 || type > 0xFF) throw new IllegalArgumentException("tipo fuera de rango: " + type);
        this.type = type;
        this.payload = payload;
    }

    @Override
    public String toString() {
        return String.format("Frame[0x%02X, %d bytes]", type, payload.length);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Frame f && f.type == type && Arrays.equals(f.payload, payload);
    }

    @Override
    public int hashCode() {
        return 31 * type + Arrays.hashCode(payload);
    }
}
