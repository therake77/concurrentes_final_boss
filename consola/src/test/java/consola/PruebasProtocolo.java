package consola;

import consola.protocolo.EstadoNodo;
import consola.protocolo.Mensaje;
import consola.protocolo.ProtocoloException;
import consola.protocolo.Trama;
import consola.protocolo.Tramas;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Mensajes agente ↔ consola (interfaces.md §9) y STATE_RESP. interfaces.md NO trae ejemplos en hexadecimal de §9:
 * los de aquí los calculó a mano el autor de la consola a partir de la tabla de §9 (no son del equipo todavía).
 * El de STATE_RESP sigue la tabla de interfaces.md §1.2 / Dog protocolo-cable.md §3.3.
 */
final class PruebasProtocolo {
    private PruebasProtocolo() {}

    static byte[] trama(Mensaje m) {
        return Tramas.codificar(m.tipo(), m.carga());
    }

    static Mensaje ida(Mensaje m) throws Exception {
        return Mensaje.decodificar(new Trama(m.tipo(), m.carga()));
    }

    static void correr() {
        System.out.println("protocolo");
        T.prueba("AG_OK: hex y ida y vuelta", () -> {
            Mensaje m = new Mensaje.Ok(7);
            T.igual("00000009c90000000000000007", T.aHex(trama(m)), "AG_OK");
            T.igual(m, ida(m), "round trip");
        });
        T.prueba("AG_KILL: hex y ida y vuelta", () -> {
            Mensaje m = new Mensaje.Kill(2, "aiworker");
            T.igual("00000013c200000000000000020008" + "6169776f726b6572", T.aHex(trama(m)), "AG_KILL");
            T.igual(m, ida(m), "round trip");
        });
        T.prueba("AG_HELLO: hex y ida y vuelta", () -> {
            Mensaje m = new Mensaje.Hello("pc1", "linux", "t", List.of("a", "bc"));
            T.igual("00000019c0" + "0003706331" + "00056c696e7578" + "000174" + "0002" + "000161" + "00026263", T.aHex(trama(m)), "AG_HELLO");
            T.igual(m, ida(m), "round trip");
        });
        T.prueba("AG_START: hex y ida y vuelta", () -> {
            Mensaje m = new Mensaje.Start(3, "mainserver-1", "vr", "c1", List.of("--x"));
            T.igual("00000026c1" + "0000000000000003" + "000c6d61696e7365727665722d31" + "00027672" + "00026331" + "0001" + "00032d2d78",
                    T.aHex(trama(m)), "AG_START");
            T.igual(m, ida(m), "round trip");
        });
        T.prueba("AG_START sin argumentos", () -> {
            Mensaje m = new Mensaje.Start(1, "r", "", "c", List.of());
            T.igual(m, ida(m), "round trip");
        });
        T.prueba("AG_STOP, AG_RESTART, AG_STATUS: ida y vuelta", () -> {
            T.igual(new Mensaje.Stop(5, "x"), ida(new Mensaje.Stop(5, "x")), "stop");
            T.igual(new Mensaje.Restart(6, "x"), ida(new Mensaje.Restart(6, "x")), "restart");
            T.igual("00000009c50000000000000009", T.aHex(trama(new Mensaje.Status(9))), "AG_STATUS");
            T.igual(new Mensaje.Status(9), ida(new Mensaje.Status(9)), "status");
        });
        T.prueba("AG_STATUS_RESP: hex y ida y vuelta", () -> {
            Mensaje m = new Mensaje.StatusResp(1, List.of(new Mensaje.Proc("a", 5, 10, 1.5f, 4096)));
            T.igual("0000002ac6" + "0000000000000001" + "0001" + "000161" + "0000000000000005" + "000000000000000a" + "3fc00000"
                    + "0000000000001000", T.aHex(trama(m)), "AG_STATUS_RESP");
            T.igual(m, ida(m), "round trip");
            Mensaje vacio = new Mensaje.StatusResp(2, List.of());
            T.igual(vacio, ida(vacio), "sin procesos");
        });
        T.prueba("AG_LOGS y AG_LOGS_RESP: hex y ida y vuelta", () -> {
            Mensaje l = new Mensaje.Logs(4, "a", 10);
            T.igual("00000010c7" + "0000000000000004" + "000161" + "0000000a", T.aHex(trama(l)), "AG_LOGS");
            T.igual(l, ida(l), "logs");
            Mensaje r = new Mensaje.LogsResp(4, List.of("x", "yz"));
            T.igual("00000014c8" + "0000000000000004" + "00000002" + "000178" + "0002797a", T.aHex(trama(r)), "AG_LOGS_RESP");
            T.igual(r, ida(r), "logs resp");
        });
        T.prueba("ERROR: hex y ida y vuelta", () -> {
            Mensaje m = new Mensaje.Error(41, 3, "no");
            T.igual("0000000f01" + "0029" + "0000000000000003" + "00026e6f", T.aHex(trama(m)), "ERROR");
            T.igual(m, ida(m), "round trip");
        });
        T.prueba("carga truncada o con bytes sobrantes: ProtocoloException", () -> {
            byte[] ok = new Mensaje.Kill(2, "aiworker").carga();
            T.lanza(ProtocoloException.class, () -> Mensaje.decodificar(new Trama(Mensaje.AG_KILL, java.util.Arrays.copyOf(ok, ok.length - 1))), "truncada");
            byte[] mas = java.util.Arrays.copyOf(ok, ok.length + 1);
            T.lanza(ProtocoloException.class, () -> Mensaje.decodificar(new Trama(Mensaje.AG_KILL, mas)), "sobrante");
            T.lanza(ProtocoloException.class, () -> Mensaje.decodificar(new Trama(Mensaje.AG_STATUS, new byte[3])), "reqId corto");
            // n de líneas absurdo
            byte[] raro = T.hex("0000000000000001" + "ffffffff");
            T.lanza(ProtocoloException.class, () -> Mensaje.decodificar(new Trama(Mensaje.AG_LOGS_RESP, raro)), "n absurdo");
            // str con UTF-8 inválido
            byte[] malUtf8 = T.hex("0000000000000001" + "0002c328");
            T.lanza(ProtocoloException.class, () -> Mensaje.decodificar(new Trama(Mensaje.AG_KILL, malUtf8)), "UTF-8 inválido");
        });
        T.prueba("tipo desconocido se ignora (null)", () -> T.verdad(Mensaje.decodificar(new Trama(0xCF, new byte[0])) == null, "debía ser null"));
        T.prueba("Tramas: lee y escribe por un flujo; rechaza largos inválidos", () -> {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Tramas t = new Tramas(new ByteArrayInputStream(new byte[0]), bos);
            t.escribir(new Mensaje.Ok(9));
            T.igual("00000009c90000000000000009", T.aHex(bos.toByteArray()), "bytes escritos");
            Tramas lector = new Tramas(new ByteArrayInputStream(bos.toByteArray()), new ByteArrayOutputStream());
            Trama f = lector.leer();
            T.igual(Mensaje.AG_OK, f.tipo(), "tipo");
            T.lanza(ProtocoloException.class, () -> new Tramas(new ByteArrayInputStream(T.hex("00000000")), bos).leer(), "largo 0");
            T.lanza(ProtocoloException.class, () -> new Tramas(new ByteArrayInputStream(T.hex("00100002c9")), bos).leer(), "largo > 1 MiB + 1");
        });
        T.prueba("reqId de una petición mal formada", () -> {
            T.igual(5L, Mensaje.reqIdDe(new Trama(Mensaje.AG_KILL, T.hex("0000000000000005" + "00"))), "reqId");
            T.igual(0L, Mensaje.reqIdDe(new Trama(Mensaje.AG_KILL, T.hex("0000"))), "demasiado corto");
            T.igual(0L, Mensaje.reqIdDe(new Trama(Mensaje.AG_HELLO, T.hex("0000000000000005"))), "HELLO no lleva reqId");
        });
        T.prueba("STATE_RESP: decodifica el ejemplo en hex", () -> {
            String hash = "ab".repeat(32);
            String hex = "02" + "0004" + "6a617661" + "02" + "0002" + "6331" + "01" + "02" + "0000000000000003" + "00000000" + "02"
                    + "0000000000000005" + "0000000000000006" + "00000020" + hash + "0001" + "50" + "0000000000000004"
                    + "0000000000000006";
            EstadoNodo e = EstadoNodo.decodificar(T.hex(hex));
            T.igual(2, e.idNodo(), "id");
            T.igual("java", e.lenguaje(), "lenguaje");
            T.igual("vr", EstadoNodo.nombreAlgoritmo(e.algoritmo()), "algoritmo");
            T.igual("c1", e.corrida(), "corrida");
            T.verdad(e.activo() && e.esLider(), "activo y líder");
            T.igual(3L, e.epoca(), "época");
            T.igual(2, e.idLider(), "idLíder");
            T.igual(5L, e.indiceConfirmado(), "confirmado");
            T.igual(6L, e.ultimoIndice(), "último");
            T.igual(hash, e.hashHex(), "hash");
            T.lanza(ProtocoloException.class, () -> EstadoNodo.decodificar(T.hex(hex + "00")), "bytes sobrantes");
            T.lanza(ProtocoloException.class, () -> EstadoNodo.decodificar(T.hex(hex.substring(0, hex.length() - 4))), "truncado");
        });
    }
}
