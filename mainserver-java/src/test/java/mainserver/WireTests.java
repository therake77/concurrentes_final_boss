package mainserver;

import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import mainserver.wire.Frame;
import mainserver.wire.FrameCodec;
import mainserver.wire.MessageType;
import mainserver.wire.WireReader;
import mainserver.wire.WireWriter;

/** Trama y primitivas del cable (heredados de Dog; interfaces.md §1). */
public final class WireTests {
    private WireTests() {}

    public static void run() {
        test("trama: ida y vuelta", () -> {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            FrameCodec w = new FrameCodec(new ByteArrayInputStream(new byte[0]), bo);
            w.write(MessageType.PING, new byte[] {1, 2, 3});
            w.write(MessageType.PONG, new byte[0]);
            FrameCodec r = new FrameCodec(new ByteArrayInputStream(bo.toByteArray()), new ByteArrayOutputStream());
            eq(new Frame(MessageType.PING, new byte[] {1, 2, 3}), r.read());
            eq(new Frame(MessageType.PONG, new byte[0]), r.read());
        });
        test("trama: largo 0 y largo mayor que 1 MiB se rechazan", () -> {
            try {
                new FrameCodec(new ByteArrayInputStream(new byte[] {0, 0, 0, 0, 1}), new ByteArrayOutputStream()).read();
                check(false, "debía fallar");
            } catch (IOException expected) { }
            // 1048578 = 0x00100002: carga de 1048577 bytes, uno más que el máximo
            byte[] huge = {0x00, 0x10, 0x00, 0x02, 1};
            try {
                new FrameCodec(new ByteArrayInputStream(huge), new ByteArrayOutputStream()).read();
                check(false, "debía fallar");
            } catch (IOException expected) { }
        });
        test("trama: carga máxima de 1 MiB se acepta", () -> {
            byte[] payload = new byte[1 << 20];
            byte[] enc = FrameCodec.encode(MessageType.PING, payload);
            Frame f = new FrameCodec(new ByteArrayInputStream(enc), new ByteArrayOutputStream()).read();
            eq(1 << 20, f.payload.length);
        });
        test("trama: truncada lanza EOF", () -> {
            try {
                new FrameCodec(new ByteArrayInputStream(new byte[] {0, 0, 0, 10, 1, 2}), new ByteArrayOutputStream()).read();
                check(false, "debía fallar");
            } catch (java.io.EOFException expected) { }
        });
        test("primitivas: ida y vuelta con UTF-8", () -> {
            byte[] b = new WireWriter().u8(255).u16(65535).u32(4000000000L).u64(-5L).str("canción ñ").bytes(new byte[] {9, 8}).toBytes();
            WireReader r = new WireReader(b);
            eq(255, r.u8());
            eq(65535, r.u16());
            eq(4000000000L, r.u32());
            eq(-5L, r.u64());
            eq("canción ñ", r.str());
            eq(new byte[] {9, 8}, r.bytes());
            eq(0, r.remaining());
        });
        test("primitivas: bytes con largo mentiroso", () -> {
            byte[] b = new WireWriter().u32(1000).raw(new byte[] {1}).toBytes();
            try {
                new WireReader(b).bytes();
                check(false, "debía fallar");
            } catch (IOException expected) { }
        });
    }
}
