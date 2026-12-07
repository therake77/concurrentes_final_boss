package mainserver.nodo;

import static mainserver.T.eq;
import static mainserver.T.check;
import static mainserver.T.hex;
import static mainserver.T.test;
import static mainserver.T.unhex;

import mainserver.node.Hashes;
import mainserver.node.In;
import mainserver.node.StateMachine;
import mainserver.node.Wal;
import mainserver.wire.FrameCodec;
import mainserver.wire.Sobre;
import mainserver.node.RegistroOpaco;
import mainserver.wire.MessageType;
import mainserver.wire.WireWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;

/**
 * Etapa 1 del nodo: vectores de protocolo-cable.md §11, wal.md §7 y maquina-estados.md §8, copiados en hexadecimal
 * (las pruebas no leen docs/).
 */
public final class NucleoTests {
    private NucleoTests() {}

    // protocolo-cable.md §11
    static final String REGISTER_AMIR = "010008313537346164363200000000000000010000000000300004616d697200000020"
            + "630dcd2966c4336691125448bbb25b4ff412a49c732db2c8abc1b8581bd710dd00000002aabb";
    static final String MESSAGE_AMIR = "020008313537346164363200000000000000020014646d3a31313936643161333a3135373461"
            + "64363200000003010203";
    static final String H1 = "6db4dded8bb8e1f862b8ef7dfcc436caa200315ddd52e1b02801a0ef4685d0e2";
    static final String H2 = "075b36de7e6aab233c227b8c66945577c3fd71c63d68e5387d5c8135fa37e1aa";

    static final String KIT_H29 = "e3fe1b13ae297754631c457f9ef2c20cd731a57c6e1db2511efdaddd44436dda";
    public static final String KIT = ""
            + "444f47570001000000036b6974edc6ea19000000560100000000000000010000004901000831353734616436320000000000"
            + "0000010000000000300004616d6972000000203ebb1c99b12b77463e97c3a0f206e4fd46176cd1b8e183816a67338c04b25e"
            + "5b00000002aa01b8c045fc000000570100000000000000020000004a01000831313936643161330000000000000001000000"
            + "00003100056a6172656d0000002046874106f9ac7f3b68a422895aa223e1ea5ed0db860f179f6362cb166c65f8ca00000002"
            + "bb02d715d0d00000005601000000000000000300000049010008313537346164363200000000000000020000000000300004"
            + "616d697200000020658447540603e4b7eaf861247e5ca182718bf9001fc67d18f37331415aefa4d100000002cc03a2d0cb26"
            + "0000004501000000000000000400000038020008313537346164363200000000000000030014646d3a31313936643161333a"
            + "31353734616436320000000b0000000000000003010203e4fe574c0000004501000000000000000500000038020008313537"
            + "346164363200000000000000030014646d3a31313936643161333a31353734616436320000000b0000000000000003010203"
            + "99331a730000004301000000000000000600000036020008646561646265656600000000000000010014646d3a3131393664"
            + "3161333a3135373461643632000000090000000000000001012e009e97000000570100000000000000070000004a03000831"
            + "35373461643632000000000000000400136772703a31353734616436322d6162633132330000001e0006506572726f730002"
            + "0008313537346164363200083131393664316133807b42740000004d01000000000000000800000040040008313537346164"
            + "3632000000000000000500136772703a31353734616436322d61626331323300000014000000010008313139366431613300"
            + "00000209094a70e1cf0000004c0100000000000000090000003f040008313139366431613300000000000000020013677270"
            + "3a31353734616436322d6162633132330000001300000001000831353734616436320000000109901d1f2d00000059010000"
            + "00000000000a0000004c010008373462386435626600000000000000010000000000330007657374616c696e000000208e52"
            + "02705183bd3a20a29e224499b0f77a8273ee33cd93cca71043c57ad4bdfc00000002dd04a1c3ef5000000042010000000000"
            + "00000b000000350200083734623864356266000000000000000200136772703a31353734616436322d616263313233000000"
            + "0900000001000000010568bd0c740000004301000000000000000c0000003608000831353734616436320000000000000006"
            + "00136772703a31353734616436322d6162633132330000000a00083734623864356266330a3f5b0000004201000000000000"
            + "000d000000350200083734623864356266000000000000000300136772703a31353734616436322d61626331323300000009"
            + "000000010000000105c2c03c970000004301000000000000000e000000360500083135373461643632000000000000000700"
            + "136772703a31353734616436322d6162633132330000000a0008313139366431613304f79ce3000000420100000000000000"
            + "0f000000350200083131393664316133000000000000000300136772703a31353734616436322d6162633132330000000900"
            + "0000010000000106edc61e660000004601000000000000001000000039060008313537346164363200000000000000080000"
            + "0000002000000010a0a1a2a3a4a5a6a7a8a9aaabacadaeaf00000002ee05000000020707c014489900000045010000000000"
            + "000011000000380600083135373461643632000000000000000900000000001f00000010a0a1a2a3a4a5a6a7a8a9aaabacad"
            + "aeaf00000002ee060000000108e367c75c000000570100000000000000120000004a01000864306533663337390000000000"
            + "0000010000000000310005416d69723200000020015f7e6bc5aeaf483724089e9252cc13b50951a6b69412522765cff4d780"
            + "306e00000002ff0771e5cc6b00000026010000000000000013000000196300083135373461643632000000000000000a0000"
            + "00000000aa8221f000000043010000000000000014000000360200083135373461643632000000000000000b0014646d3a31"
            + "353734616436323a31313936643161330000000900000000000000010104f9510c0000001101000000000000001500000004"
            + "02000831278a07760000000d010000000000000016000000004c233a41000000930100000000000000170000008607000831"
            + "35373461643632000000000000000c0014646d3a31313936643161333a313537346164363200000059000000000000000501"
            + "6d65746100000002000000202bc3005122bbe656d2258d35fd127bd33c1146bb275b838bda6ab51213195a3f00000020957c"
            + "f616909d1c361a84b0752abe05672198394763ff59922c0068f801afe3b29312fe700000006e010000000000000018000000"
            + "610700083734623864356266000000000000000400136772703a31353734616436322d616263313233000000350000000100"
            + "000005016d65746100000001000000202bc3005122bbe656d2258d35fd127bd33c1146bb275b838bda6ab51213195a3f1ed7"
            + "461c0000006e010000000000000019000000610700083131393664316133000000000000000400136772703a313537346164"
            + "36322d616263313233000000350000000100000005016d6574610000000100000020957cf616909d1c361a84b0752abe0567"
            + "2198394763ff59922c0068f801afe3b216ee2ca20000004b01000000000000001a0000003e07000831353734616436320000"
            + "00000000000d0014646d3a31313936643161333a3135373461643632000000110000000000000005016d6574610000000089"
            + "8229fb0000006e01000000000000001b000000610700083135373461643632000000000000000e0014646d3a313139366431"
            + "61333a3135373461643632000000340000000000000005016d657461000000010000001f2bc3005122bbe656d2258d35fd12"
            + "7bd33c1146bb275b838bda6ab51213195afbeaf3bb0000003c01000000000000001c0000002f020008646561646265656600"
            + "000000000000020014646d3a31313936643161333a313537346164363200000002000071e2957d0000002601000000000000"
            + "001d00000019630008646561646265656600000000000000030000000000009e185b6b"            ;

    public static void run() throws Exception {
        System.out.println("Núcleo del nodo");

        test("SHA-256 (protocolo-cable.md §11 de Dog)", () -> {
            byte[] k = unhex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
            eq("630dcd2966c4336691125448bbb25b4ff412a49c732db2c8abc1b8581bd710dd", hex(Hashes.sha256(k)));
        });

        test("tramas que arma el nodo (protocolo-cable.md §11 de Dog)", () -> {
            eq("000000121201000c3139322e3136382e312e31301b59", hex(FrameCodec.encode(MessageType.REDIRECT,
                    new WireWriter().u8(1).str("192.168.1.10").u16(7001).toBytes())));
            eq("00000009800401020000026331", hex(FrameCodec.encode(0x80,
                    new WireWriter().u8(4).u8(1).u8(2).u8(0).str("c1").toBytes())));
        });

        test("sobre provisional de interfaces.md §4: tipo, origen, seq y cuerpo", () -> {
            Sobre s = new Sobre(1, "ms-2", 7, unhex("0a0b"));
            eq("01" + "0004" + "6d732d32" + "0000000000000007" + "0a0b", hex(s.codificar()));
            Sobre d = Sobre.decodificar(s.codificar());
            eq(1, d.tipo());
            eq("ms-2", d.origen());
            eq(7L, d.seq());
            eq("0a0b", hex(d.cuerpo()));
            eq("", hex(Sobre.decodificar(unhex("0100016100000000000000ff")).cuerpo()));
            check(Sobre.decodificar(unhex("01000561")) == null, "origen truncado");
            check(Sobre.decodificar(unhex("010001ff0000000000000001")) == null, "UTF-8 inválido");
            check(Sobre.decodificar(unhex("0100016100000000")) == null, "seq truncado");
        });

        test("hash del historial h1 y h2 (protocolo-cable.md §5 de Dog)", () -> {
            byte[] h1 = Hashes.chain(new byte[32], 1, unhex(REGISTER_AMIR));
            eq(H1, hex(h1));
            eq(H2, hex(Hashes.chain(h1, 2, unhex(MESSAGE_AMIR))));
        });

        test("CRC32 de control (wal.md §3 de Dog)", () -> {
            CRC32 c = new CRC32();
            c.update("123456789".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            eq(0xCBF43926L, c.getValue());
        });

        test("cabeceras y registros del WAL (wal.md §7 de Dog)", () -> {
            eq("444f475700010104000263 31e374054e".replace(" ", ""), hex(Wal.header(1, 4, "c1")));
            eq("444f475700010000 00036b6974edc6ea19".replace(" ", ""), hex(Wal.header(0, 0, "kit")));
            eq("0000000401616263e27b861c", hex(Wal.record(1, unhex("616263"))));
            byte[] kitRec = Wal.record(1, new WireWriter().u64(1).bytes(unhex(REGISTER_AMIR)).toBytes());
            eq("0000005601000000000000000100000049" + REGISTER_AMIR + "6744643d", hex(kitRec));
        });

        test("kit de Dog como bytes opacos: h29, resultados y determinismo", () -> {
            Wal.Contents c = Wal.parse(unhex(KIT));
            eq(29, c.records.size());
            StateMachine a = new RegistroOpaco();
            StateMachine b = new RegistroOpaco();
            for (int i = 0; i < 29; i++) {
                In in = new In(c.records.get(i).payload);
                long idx = in.u64();
                byte[] entry = in.bytes();
                eq((long) (i + 1), idx);
                int res = a.apply(idx, entry).result();
                b.apply(idx, entry);
                int esperado = switch (i + 1) {
                    case 5 -> StateMachine.DUPLICATE;       // mismo origen y seq que el índice 4
                    case 21 -> StateMachine.BAD_REQUEST;    // sobre truncado
                    case 22 -> StateMachine.INTERNAL;       // entrada vacía
                    default -> StateMachine.OK;
                };
                if (res != esperado) throw new AssertionError("índice " + (i + 1) + ": " + res + " ≠ " + esperado);
            }
            eq(KIT_H29, hex((byte[]) a.progress()[1]));
            eq(hex(a.stateHash()), hex(b.stateHash()));
            check(!hex(a.stateHash()).equals(hex(new RegistroOpaco().stateHash())), "el estado cambió");
        });

        test("registro opaco: vista de clientes, duplicados y orden", () -> {
            RegistroOpaco sm = new RegistroOpaco();
            byte[] e = new Sobre(1, "ms-1", 1, unhex("aa")).codificar();
            StateMachine.Applied r1 = sm.apply(1, e);
            eq(StateMachine.OK, r1.result());
            StateMachine.Applied r2 = sm.apply(2, e);
            eq(StateMachine.DUPLICATE, r2.result());
            eq(1L, r2.originalIndex());
            eq(StateMachine.OK, r2.originalResult());
            eq(hex(e), hex(sm.clientView(1)));
            eq("00" + "0000" + "0000000000000000", hex(sm.clientView(2)));   // lápida
            eq(hex(e), hex(sm.originalEntry(2)));
            check(sm.hasChunk("ab") && sm.chunkIds().isEmpty(), "no referencia blobs y no deja borrar ninguno");
            boolean fuera = false;
            try {
                sm.apply(5, e);
            } catch (IllegalStateException x) {
                fuera = true;
            }
            check(fuera, "índice fuera de orden");
        });

        test("WAL: crear, reabrir, truncar la cola y abortar por cabecera", () -> {
            Path dir = Files.createTempDirectory("walprueba");
            Path p = Wal.pathFor(dir, "c1", 2, "raft");
            Files.createDirectories(p.getParent());
            Files.write(p.resolveSibling(p.getFileName() + ".tmp"), new byte[] {1, 2, 3});
            try (Wal w = Wal.open(p, 1, 2, "c1", s -> {})) {
                eq(0, w.records().size());
                check(!Files.exists(p.resolveSibling(p.getFileName() + ".tmp")), "borra el .tmp");
                w.append(1, unhex("616263"), true).get();
                w.append(2, unhex("6465"), false).get();
            }
            byte[] full = Files.readAllBytes(p);
            Files.write(p, java.util.Arrays.copyOf(full, full.length - 3));     // último registro truncado
            try (Wal w = Wal.open(p, 1, 2, "c1", s -> {})) {
                eq(1, w.records().size());
                eq("616263", hex(w.records().get(0).payload));
                w.append(3, unhex("ff"), true).get();
            }
            try (Wal w = Wal.open(p, 1, 2, "c1", s -> {})) {
                eq(2, w.records().size());
                eq(3, w.records().get(1).type);
            }
            for (Object[] bad : new Object[][] {{1, 2, "c2"}, {2, 2, "c1"}, {1, 3, "c1"}}) {
                try (Wal w = Wal.open(p, (Integer) bad[0], (Integer) bad[1], (String) bad[2], s -> {})) {
                    throw new AssertionError("debió rechazar " + java.util.Arrays.toString(bad));
                } catch (Wal.WalException expected) {
                    // ok
                }
            }
            byte[] d = Files.readAllBytes(p);
            d[0] = 'X';
            Files.write(p, d);
            try (Wal w = Wal.open(p, 1, 2, "c1", s -> {})) {
                throw new AssertionError("debió rechazar la magia");
            } catch (Wal.WalException expected) {
                // ok
            }
        });
    }
}
