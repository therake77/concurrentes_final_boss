package mainserver.nodo;

import static mainserver.T.eq;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import mainserver.node.Hashes;
import mainserver.node.Wal;
import mainserver.wire.FrameCodec;
import mainserver.wire.TendermintType;
import mainserver.wire.WireWriter;

/** Vectores de tendermint.md §13, armados como los arma mainserver.tendermint.TendermintEngine. */
public final class TendermintTests {
    private TendermintTests() {}

    static final String MSG = NucleoTests.MESSAGE_AMIR;
    static final String BLOCK = "0000000000000001000000010000003" + "0" + MSG;
    static final String ID = "7e69182454a32b9b18a93d309c83d7cadcfb6a8b90bfc2e8df6846f0db30a8f8";

    public static void run() {
        System.out.println("Tendermint (mainserver.tendermint)");
        test("bloques e idBloque de tendermint.md §13", () -> {
            byte[] b = new WireWriter().u64(1).u32(1).bytes(unhex(MSG)).toBytes();
            eq(BLOCK, hex(b));
            eq(ID, hex(Hashes.sha256(b)));
            byte[] empty = new WireWriter().u64(2).u32(0).toBytes();
            eq("000000000000000200000000", hex(empty));
            eq("6cf3a1796a1e780039b65b88a78ab7fdb1f592d12cc2e5678bbd3ab139278cec", hex(Hashes.sha256(empty)));
        });
        test("tramas de tendermint.md §13", () -> {
            eq("000000316100000000000000010000000000000020" + ID, hex(FrameCodec.encode(TendermintType.PREVOTE,
                    new WireWriter().u64(1).u32(0).bytes(unhex(ID)).toBytes())));
            eq("000000116100000000000000010000000000000000", hex(FrameCodec.encode(TendermintType.PREVOTE,
                    new WireWriter().u64(1).u32(0).bytes(new byte[0]).toBytes())));
            eq("000000316200000000000000010000000000000020" + ID, hex(FrameCodec.encode(TendermintType.PRECOMMIT,
                    new WireWriter().u64(1).u32(0).bytes(unhex(ID)).toBytes())));
            eq("00000009640000000000000001", hex(FrameCodec.encode(TendermintType.BLOCK_REQ,
                    new WireWriter().u64(1).toBytes())));
            eq("0000000d65000000000000000300000000", hex(FrameCodec.encode(TendermintType.BLOCK_RESP,
                    new WireWriter().u64(3).u32(0).toBytes())));
            eq("0000005560000000000000000100000000ffffffff00000040" + BLOCK, hex(FrameCodec.encode(
                    TendermintType.PROPOSAL, new WireWriter().u64(1).u32(0).u32(0xFFFFFFFFL).bytes(unhex(BLOCK)).toBytes())));
            eq("0000003563" + "00000030" + MSG, hex(FrameCodec.encode(TendermintType.TX,
                    new WireWriter().bytes(unhex(MSG)).toBytes())));
            eq("00000051650000000000000001000000010000004" + "0" + BLOCK, hex(FrameCodec.encode(
                    TendermintType.BLOCK_RESP, new WireWriter().u64(1).u32(1).bytes(unhex(BLOCK)).toBytes())));
        });
        test("WAL de tendermint.md §13", () -> {
            eq("444f4757000103010002633" + "1665c2b35", hex(Wal.header(3, 1, "c1")));
            eq("00000032020000000000000001000000000100000020" + ID + "f3680539",
                    hex(Wal.record(2, new WireWriter().u64(1).u32(0).u8(1).bytes(unhex(ID)).toBytes())));
            eq("0000001202000000000000000100000001020000000094550c63",
                    hex(Wal.record(2, new WireWriter().u64(1).u32(1).u8(2).bytes(new byte[0]).toBytes())));
            eq("0000005501000000000000000100000000ffffffff00000040" + BLOCK + "efa33a2a",
                    hex(Wal.record(1, new WireWriter().u64(1).u32(0).u32(0xFFFFFFFFL).bytes(unhex(BLOCK)).toBytes())));
            eq("000000510300000000000000010000000000000040" + BLOCK + "b84e36be",
                    hex(Wal.record(3, new WireWriter().u64(1).u32(0).bytes(unhex(BLOCK)).toBytes())));
            eq("000000510400000000000000010000000000000040" + BLOCK + "627a78a6",
                    hex(Wal.record(4, new WireWriter().u64(1).u32(0).bytes(unhex(BLOCK)).toBytes())));
        });
    }
}
