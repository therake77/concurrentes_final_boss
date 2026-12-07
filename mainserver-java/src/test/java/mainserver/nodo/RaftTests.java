package mainserver.nodo;

import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;

import mainserver.node.Wal;
import mainserver.wire.FrameCodec;
import mainserver.wire.RaftType;
import mainserver.wire.WireWriter;

/** Vectores de raft.md §11, armados como los arma mainserver.raft.RaftEngine. */
public final class RaftTests {
    private RaftTests() {}

    static final String MSG = NucleoTests.MESSAGE_AMIR;

    public static void run() {
        System.out.println("Raft (mainserver.raft)");
        test("tramas de raft.md §11", () -> {
            eq("0000001a40000000000000000502000000000000000a0000000000000004", hex(FrameCodec.encode(RaftType.REQUEST_VOTE,
                    new WireWriter().u64(5).u8(2).u64(10).u64(4).toBytes())));
            eq("0000000a41000000000000000501", hex(FrameCodec.encode(RaftType.REQUEST_VOTE_RESP,
                    new WireWriter().u64(5).u8(1).toBytes())));
            eq("0000002642000000000000000502000000000000000b0000000000000005000000000000000b00000000",
                    hex(FrameCodec.encode(RaftType.APPEND_ENTRIES,
                            new WireWriter().u64(5).u8(2).u64(11).u64(5).u64(11).u32(0).toBytes())));
            eq("0000001a43000000000000000501000000000000000b000000000000000b", hex(FrameCodec.encode(
                    RaftType.APPEND_ENTRIES_RESP, new WireWriter().u64(5).u8(1).u64(11).u64(11).toBytes())));
            eq("0000001a4300000000000000050000000000000000000000000000000007", hex(FrameCodec.encode(
                    RaftType.APPEND_ENTRIES_RESP, new WireWriter().u64(5).u8(0).u64(0).u64(7).toBytes())));
            eq("0000006242000000000000000502000000000000000a00000000000000040000000000000009000000010000000000000005"
                    + "00000030" + MSG, hex(FrameCodec.encode(RaftType.APPEND_ENTRIES, new WireWriter().u64(5).u8(2)
                    .u64(10).u64(4).u64(9).u32(1).u64(5).bytes(mainserver.T.unhex(MSG)).toBytes())));
        });
        test("registros del WAL de raft.md §11", () -> {
            eq("0000000a010000000000000005024fafdf14", hex(Wal.record(1, new WireWriter().u64(5).u8(2).toBytes())));
            eq("0000001902000000000000000c00000001000000000000000600000000449a775c",
                    hex(Wal.record(2, new WireWriter().u64(12).u32(1).u64(6).bytes(new byte[0]).toBytes())));
            eq("0000000903000000000000000b5d3e8805", hex(Wal.record(3, new WireWriter().u64(11).toBytes())));
            eq("0000004902000000000000000b000000010000000000000005" + "00000030" + MSG + "6299a2fa",
                    hex(Wal.record(2, new WireWriter().u64(11).u32(1).u64(5).bytes(mainserver.T.unhex(MSG)).toBytes())));
        });
    }
}
