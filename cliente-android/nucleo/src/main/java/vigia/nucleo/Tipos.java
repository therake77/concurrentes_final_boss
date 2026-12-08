package vigia.nucleo;

/** Números de las tramas que usa el cliente (interfaces.md §1.2, §2 y §2.4). */
public final class Tipos {
    private Tipos() {}

    public static final int ERROR = 0x01;
    public static final int PING = 0x02;
    public static final int PONG = 0x03;
    public static final int STATE_REQ = 0x04;
    public static final int STATE_RESP = 0x05;

    public static final int CLIENT_HELLO = 0x10;
    public static final int CLIENT_WELCOME = 0x11;
    public static final int REDIRECT = 0x12;
    public static final int SUBMIT = 0x13;
    public static final int SUBMIT_OK = 0x14;
    public static final int EVENT = 0x15;
    public static final int HISTORY_REQ = 0x16;
    public static final int HISTORY_RESP = 0x17;
    public static final int SUBSCRIBE = 0x18;
    public static final int SUBSCRIBE_OK = 0x19;
    public static final int ENROLL = 0x1A;
    public static final int ENROLL_OK = 0x1B;
    public static final int MODEL_ACTIVATE = 0x1C;
    public static final int MODEL_ACTIVATE_OK = 0x1D;
    public static final int CATALOG_REQ = 0x1E;
    public static final int CATALOG = 0x1F;

    // Puerto de archivos
    public static final int FILE_PUT = 0x70;
    public static final int FILE_PUT_OK = 0x71;
    public static final int FILE_GET = 0x72;
    public static final int FILE_DATA = 0x73;

    /** Papel que se declara en {@code CLIENT_HELLO}. */
    public static final int PAPEL_VIGILANTE = 1;
    public static final int PAPEL_REGISTROS = 2;
    public static final int PAPEL_ALTA = 3;
}
