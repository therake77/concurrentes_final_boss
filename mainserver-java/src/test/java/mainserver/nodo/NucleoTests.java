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
import mainserver.node.MaquinaEstados;
import mainserver.node.MensajesCliente;
import mainserver.config.ClusterConfig;
import java.util.List;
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

    // maquina-estados.md §7 (kit v1)
    static final Object[][] KIT_ME = {
            {"06001361646d696e2d3137333336303030303030303000000000000000010001001f687474703a2f2f3139322e3136382e35302e32313a383038302f766964656f0006507565727461", 0},
            {"06001361646d696e2d3137333336303030303030303000000000000000020001001f687474703a2f2f3139322e3136382e35302e32323a383038302f766964656f0005506174696f", 32},
            {"0500176d6f64656c6f2d33633264343933613031613735626665000000000000000101000000203c2d493a01a75bfecc82d86ceb180a1318d50f3ec9ae1a8ca9eca8d26e527906", 0},
            {"0500176d6f64656c6f2d6135663537343430633534623366666400000000000000010200000020a5f57440c54b3ffd62a17221170b4f7f4f7e0ce6cd2db03ae43becea453c30710000", 0},
            {"0300116d73312d3137333336303030303030303000000000000000010003416e610003000000201a5918b7cac314aec2ee8f515ef2ecab03fc8d13e9a26ec6d86de8ac88260fff00000020c97c121a37e664a6ccbe874f9b0afb22e21661305772e0c2939e61ddfdb749240000002001b1ee4cbeb5e12d7f78cdaa1779b8f17162871dad9e00d5224a65f48128212800000020191904440c3a567c054e56ee1831204c422553732b255ad562f7034e5454355400000020e2711845540d7fd337cc294e3074297dcf792cc4d4bff85fe3ee1a2198f7dec400000020b08c811619ab6a28242d275d964c74c9f0ae0aa9159373d8f4441d2832b6906a00000001000000803f80000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000", 0},
            {"0100116d73312d31373333363030303030303030000000000000000201000100000193a29e3ea0000000010000002070149fad0bf579bf60634621c2b2a80490b624c014d3d716deaf7b5db698a16300010064005000400040000000013f547ae1", 0},
            {"0100116d73312d31373333363030303030303030000000000000000201000100000193a29e3ea0000000010000002070149fad0bf579bf60634621c2b2a80490b624c014d3d716deaf7b5db698a16300010064005000400040000000013f547ae1", 0xFFFF},
            {"02001a616e642d31613262336334642d3137333336303030303030303000000000000000010018496e677265736f206d616e75616c20646520707275656261", 0},
            {"02001a616e642d31613262336334642d3137333336303030303030303000000000000000020000", 31},
            {"0300116d73312d31373333363030303030303030000000000000000300044265746f000300000020d8979bdba8d139242afd46a0c9f04b3c42fc87c419ddd8d3e53ed3c345bfde5300000020a872d19157c2dd2b5c3530a49c01127d29d6bbb7f620f8885bcfaa7e08a47694000000200e6fece54a113833f167b0dcfc83d3ae078b6eb4a13d4ac5d598b5054de744110000002012aef4104eaf5b429ce2f3645fa7e28e2c7d22271655a0949bc095eef4d92cb100000020a992bd0e9d7bcf089f04d999fd86970acedf2db3507fdfc2a5733b4775b2573200000020e86c6486471804e25a43f58a063977ae3af96c0e4a036df4687f4504c88cee630000000000000080000000003f800000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000", 34},
            {"0100116d73312d31373333363030303030303030000000000000000401000100000193a29e42880000000100000020bf6039d8acf8981f85515b3194f63128408cc4107258f66a96935e1652e2db220001000a000a00320032000000093f666666", 33},
            {"0800116d73312d3137333336303030303030303000000000000000050201", 0},
            {"0800116d73332d3137333336303030303035303000000000000000010201", 32},
            {"0a001361646d696e2d31373333363030303030303030000000000000000302020006656d622d763100000020b777e46ab3028300f2705431d43950351bb16c8a3a6b129c22bfeb1a509be1db0000000000000014000000803c23d70a3f6666663a03126f000000000000002a0000", 0},
            {"0500176d6f64656c6f2d6561376564663435353063376132326400000000000000010200000020ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca50000", 35},
            {"0500176d6f64656c6f2d6561376564663435353063376132326400000000000000020200000020ea7edf4550c7a22d9e2b0835aa7d51b36b328c043aee649fcd01b6720d0e0ca500010000000100000080000000003f800000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000", 0},
            {"0100116d73312d31373333363030303030303030000000000000000601000100000193a29e467000000001000000208c856b1f52b64d213818f88e749e061de7c434a6dc02726b70d75c54f183f93a00010064005000400040000000003e4ccccd", 0},
            {"0100116d73312d31373333363030303030303030000000000000000701000100000193a29e4a580000000700000020851b801d208222b64450deaab7fa0b1954dffe03bf442eccbc8439acdc2a512c00010064005000400040000000003e4ccccd", 31},
            {"ff", 1},
            {"", 0xFFFE},
            {"63001a616e642d31613262336334642d3137333336303030303030303000000000000000030102", 30},
            {"07001361646d696e2d3137333336303030303030303000000000000000040001", 0},
            {"07001361646d696e2d3137333336303030303030303000000000000000050001", 33},
            {"01001562656e63682d312d31373333363030303030303030000000000000000100000000000193a29e4e4000000000000000200000000000000000000000000000000000000000000000000000000000000000000100000000000100010000000000000000", 0},
            {"0900116d73322d31373333363030323030303030000000000000000102", 0},
            {"02001a616e642d31613262336334642d3137333336303030303030303000000000000000040005546578746f00", 1},
    };
    static final String KIT_ME_HASH = "e5dd8bbb596c4e66cc008fa8975d813176420285c6db3bd65d5233e0f1dedb87";
    static final String KIT_ME_ESTADO = "7f63cecf4532b64f7c4bac4593c0f2317267e77a413afa5a2680753989210e60";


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

        test("sobre de maquina-estados.md §1: tipo, origen, seq y cuerpo", () -> {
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

        test("kit de maquina-estados.md §7: resultados, hashHistorial y determinismo", () -> {
            MaquinaEstados a = new MaquinaEstados(4);
            MaquinaEstados b = new MaquinaEstados(4);
            for (int i = 0; i < KIT_ME.length; i++) {
                byte[] e = unhex((String) KIT_ME[i][0]);
                int esperado = (Integer) KIT_ME[i][1];
                StateMachine.Applied r = a.apply(i + 1, e);
                b.apply(i + 1, e);
                if (r.result() != esperado)
                    throw new AssertionError("índice " + (i + 1) + ": " + r.result() + " ≠ " + esperado);
            }
            eq(KIT_ME_HASH, hex((byte[]) a.progress()[1]));
            eq(hex(a.stateHash()), hex(b.stateHash()));
            eq(KIT_ME_ESTADO, hex(a.stateHash()));
        });

        test("kit: estado final (personas, cámaras, modelos, trabajos, detecciones)", () -> {
            MaquinaEstados sm = new MaquinaEstados(4);
            StateMachine.Applied dup = null;
            for (int i = 0; i < KIT_ME.length; i++) {
                StateMachine.Applied r = sm.apply(i + 1, unhex((String) KIT_ME[i][0]));
                if (i + 1 == 7) dup = r;
            }
            eq(6L, dup.originalIndex());
            eq(0, dup.originalResult());
            eq(1, sm.personas().size());
            eq("Ana", sm.personas().get(0).nombre());
            eq(1.0f, sm.personas().get(0).prototipo()[1]);
            eq(0, sm.camaras().size());
            eq(1, sm.versionDetector());
            eq(2, sm.versionEmbeddings());
            eq(List.of(14L), sm.trabajos());
            eq(3L, sm.detecciones());
            check(sm.viva(1) && sm.viva(2) && sm.viva(3) && sm.viva(4), "las 4 vivas");
            eq(hex(unhex((String) KIT_ME[0][0])), hex(sm.clientView(1)));
            eq("0000000000000000000000", hex(sm.clientView(2)));   // lápida
            check(sm.hasChunk(hex(Hashes.sha256("frame1".getBytes()))), "frame referenciado");
            check(sm.hasChunk(hex(Hashes.sha256("rec2".getBytes()))), "recorte referenciado");
            check(!sm.hasChunk(hex(Hashes.sha256("frame4".getBytes()))), "frame de una detección rechazada");
            boolean fuera = false;
            try {
                sm.apply(99, new byte[0]);
            } catch (IllegalStateException x) {
                fuera = true;
            }
            check(fuera, "índice fuera de orden");
        });

        test("mensajes de cliente (interfaces.md §2.7)", () -> {
            List<ClusterConfig.NodeAddress> nodos = List.of(
                    new ClusterConfig.NodeAddress(1, "192.168.50.11", 7001, 7101, 7201),
                    new ClusterConfig.NodeAddress(2, "192.168.50.12", 7002, 7102, 7202));
            eq("0000003d1100000000000000010201000000000000002a000201000d3139322e3136382e35302e31311b591c2102000d3139322e3136382e35302e31321b5a1c22",
                    hex(FrameCodec.encode(MessageType.CLIENT_WELCOME, MensajesCliente.welcome(1, 2, 1, 42, nodos))));
            eq("00000011190000000000000002000000000000002a",
                    hex(FrameCodec.encode(MessageType.SUBSCRIBE_OK, MensajesCliente.subscribeOk(2, 42))));
            eq("00000026010014000000000000000300196c6120666f746f2032206e6f207469656e6520726f7374726f",
                    hex(FrameCodec.encode(MessageType.ERROR, MensajesCliente.error(20, 3, "la foto 2 no tiene rostro"))));
            // CATALOG del ejemplo: índice 44, embeddings v2, detector v1, persona 1 "Ana", cámara 1 "Puerta".
            MaquinaEstados sm = new MaquinaEstados(4);
            for (int i = 0; i < 5; i++) sm.apply(i + 1, unhex((String) KIT_ME[i][0]));
            byte[] cuerpo = sm.catalogo();
            byte[] esperado = unhex("000000511f0000000000000005000000000000002c00000002000000010001000000010003416e61000100010006507565727461001f687474703a2f2f3139322e3136382e35302e32313a383038302f766964656f");
            // Mismo formato; solo cambian el índice (5 en lugar de 44) y la versión de embeddings (1 en lugar de 2).
            eq(hex(java.util.Arrays.copyOfRange(esperado, 13 + 8 + 8, esperado.length)),
                    hex(java.util.Arrays.copyOfRange(cuerpo, 16, cuerpo.length)));
            eq("0000000000000005" + "00000001" + "00000001", hex(java.util.Arrays.copyOfRange(cuerpo, 0, 16)));
            check(MensajesCliente.permitidaAClientes(mainserver.wire.Sobre.decodificar(unhex((String) KIT_ME[23][0]))),
                    "DETECTION sintética");
            check(!MensajesCliente.permitidaAClientes(mainserver.wire.Sobre.decodificar(unhex((String) KIT_ME[5][0]))),
                    "DETECTION real");
            check(!MensajesCliente.permitidaAClientes(mainserver.wire.Sobre.decodificar(unhex((String) KIT_ME[4][0]))),
                    "PERSON_ADD");
            check(MensajesCliente.permitidaAClientes(mainserver.wire.Sobre.decodificar(unhex((String) KIT_ME[7][0]))),
                    "MANUAL_ENTRY");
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
