package mainserver.wire;

/** Tramas del puerto de archivos, rango 0x70-0x7F (docs/archivos.md §4). Solo los números. */
public final class FileType {
    private FileType() {}

    public static final int FIRST = 0x70, LAST = 0x7F;

    // cliente <-> nodo
    public static final int FILE_PUT = 0x70;
    public static final int FILE_PUT_OK = 0x71;
    public static final int FILE_GET = 0x72;
    public static final int FILE_DATA = 0x73;
    // nodo <-> nodo
    public static final int FILE_REPLICATE = 0x74;
    public static final int FILE_REPLICATE_OK = 0x75;
    public static final int FILE_FETCH = 0x76;
    public static final int FILE_FETCH_RESP = 0x77;
}
