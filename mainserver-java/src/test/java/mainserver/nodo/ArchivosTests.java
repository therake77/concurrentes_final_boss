package mainserver.nodo;

import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import mainserver.node.Hashes;
import mainserver.wire.FileType;
import mainserver.wire.FrameCodec;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;

/** Vectores de archivos.md §13 que arma o verifica el nodo (el cifrado de los trozos es de los clientes). */
public final class ArchivosTests {
    private ArchivosTests() {}

    static final String CHUNK0 = "3d41510db40fa7caadc3e1ab56a79e4220ef59d128e63478fe";
    static final String ID0 = "2bc3005122bbe656d2258d35fd127bd33c1146bb275b838bda6ab51213195a3f";

    public static void run() {
        System.out.println("Archivos (puerto de archivos del nodo)");
        test("idTrozo = SHA-256(trozo) (archivos.md §13)", () -> {
            eq(ID0, hex(Hashes.sha256(unhex(CHUNK0))));
            eq("957cf616909d1c361a84b0752abe05672198394763ff59922c0068f801afe3b2",
                    hex(Hashes.sha256(unhex("e9c0b5c70ff158a9aabed6f450d8fa84"))));
        });
        test("tramas del puerto de archivos (archivos.md §13)", () -> {
            byte[] id = unhex(ID0), data = unhex(CHUNK0);
            eq("0000004a7000000000000000010000002" + "0" + ID0 + "00000019" + CHUNK0,
                    hex(FrameCodec.encode(FileType.FILE_PUT, new WireWriter().u64(1).bytes(id).bytes(data).toBytes())));
            eq("0000000a71000000000000000103", hex(FrameCodec.encode(FileType.FILE_PUT_OK,
                    new WireWriter().u64(1).u8(3).toBytes())));
            eq("0000002d720000000000000002000000" + "20" + ID0, hex(FrameCodec.encode(FileType.FILE_GET,
                    new WireWriter().u64(2).bytes(id).toBytes())));
            eq("0000004a730000000000000002000000" + "20" + ID0 + "00000019" + CHUNK0, hex(FrameCodec.encode(
                    FileType.FILE_DATA, new WireWriter().u64(2).bytes(id).bytes(data).toBytes())));
            eq("0000004a740000000000000009000000" + "20" + ID0 + "00000019" + CHUNK0, hex(FrameCodec.encode(
                    FileType.FILE_REPLICATE, new WireWriter().u64(9).bytes(id).bytes(data).toBytes())));
            eq("00000009750000000000000009", hex(FrameCodec.encode(FileType.FILE_REPLICATE_OK,
                    new WireWriter().u64(9).toBytes())));
            eq("0000002d76000000000000000a000000" + "20" + ID0, hex(FrameCodec.encode(FileType.FILE_FETCH,
                    new WireWriter().u64(10).bytes(id).toBytes())));
            eq("0000000e77000000000000000a0000000000", hex(FrameCodec.encode(FileType.FILE_FETCH_RESP,
                    new WireWriter().u64(10).u8(0).bytes(new byte[0]).toBytes())));
            eq("0000000d01000a00000000000000020000", hex(FrameCodec.encode(MessageType.ERROR,
                    new WireWriter().u16(10).u64(2).str("").toBytes())));
        });
    }
}
