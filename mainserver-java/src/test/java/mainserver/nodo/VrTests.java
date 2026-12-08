package mainserver.nodo;

import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import mainserver.node.Wal;
import mainserver.wire.FrameCodec;
import mainserver.wire.VrType;
import mainserver.wire.WireWriter;

/** Vectores de vr.md §11, armados como los arma mainserver.vr.VrEngine. */
public final class VrTests {
    private VrTests() {}

    static final String MSG = NucleoTests.MESSAGE_AMIR;

    public static void run() {
        System.out.println("VR (mainserver.vr)");
        test("tramas de vr.md §11", () -> {
            eq("00000011510000000000000005000000000000000b", hex(FrameCodec.encode(VrType.PREPARE_OK,
                    new WireWriter().u64(5).u64(11).toBytes())));
            eq("00000019520000000000000005000000000000000b000000000000000b", hex(FrameCodec.encode(VrType.COMMIT,
                    new WireWriter().u64(5).u64(11).u64(11).toBytes())));
            eq("00000009530000000000000006", hex(FrameCodec.encode(VrType.START_VIEW_CHANGE,
                    new WireWriter().u64(6).toBytes())));
            eq("000000215400000000000000060000000000000005000000000000000b000000000000000a",
                    hex(FrameCodec.encode(VrType.DO_VIEW_CHANGE, new WireWriter().u64(6).u64(5).u64(11).u64(10).toBytes())));
            eq("000000115600000000000000060000000000000007", hex(FrameCodec.encode(VrType.GET_STATE,
                    new WireWriter().u64(6).u64(7).toBytes())));
            eq("00000025570000000000000006000000000000000b000000000000000b000000000000000b00000000",
                    hex(FrameCodec.encode(VrType.NEW_STATE, new WireWriter().u64(6).u64(11).u64(11).u64(11).u32(0).toBytes())));
            eq("00000051500000000000000005000000000000000b000000000000000a00000001" + "00000030" + MSG,
                    hex(FrameCodec.encode(VrType.PREPARE, new WireWriter().u64(5).u64(11).u64(10).u32(1)
                            .bytes(unhex(MSG)).toBytes())));
            eq("00000059550000000000000006000000000000000b000000000000000a000000000000000a00000001" + "00000030" + MSG,
                    hex(FrameCodec.encode(VrType.START_VIEW, new WireWriter().u64(6).u64(11).u64(10).u64(10).u32(1)
                            .bytes(unhex(MSG)).toBytes())));
        });
        test("WAL de vr.md §11", () -> {
            eq("444f4757000102030002633" + "1d7c0abf0", hex(Wal.header(2, 3, "c1")));
            eq("00000011010000000000000006000000000000000504236934", hex(Wal.record(1, new WireWriter().u64(6).u64(5).toBytes())));
            eq("0000001101000000000000000600000000000000069d2a388e", hex(Wal.record(1, new WireWriter().u64(6).u64(6).toBytes())));
            eq("0000000d020000000000000008000000002e397f6c", hex(Wal.record(2, new WireWriter().u64(8).u32(0).toBytes())));
            eq("0000000903000000000000000b5d3e8805", hex(Wal.record(3, new WireWriter().u64(11).toBytes())));
            eq("0000004102000000000000000b00000001" + "00000030" + MSG + "7e096459",
                    hex(Wal.record(2, new WireWriter().u64(11).u32(1).bytes(unhex(MSG)).toBytes())));
        });
    }
}
