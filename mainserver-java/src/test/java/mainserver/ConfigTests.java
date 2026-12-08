package mainserver;

import mainserver.config.ClusterConfig;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static mainserver.T.check;
import static mainserver.T.eq;
import static mainserver.T.test;

public final class ConfigTests {
    private ConfigTests() {}

    static ClusterConfig parse(String text) throws IOException {
        return ClusterConfig.load(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    static void rejects(String text, String contains) {
        try {
            parse(text);
            check(false, "debía fallar: " + text);
        } catch (IOException e) {
            check(e.getMessage().contains(contains), "mensaje inesperado: " + e.getMessage());
        }
    }

    public static void run() {
        test("config: claves con prefijo y valores por defecto", () -> {
            ClusterConfig c = parse("node.1=a:1:2:3\nraft.heartbeat=50\nvr.heartbeat=70\nfiles.put.timeout=1500\nweb.port=8080\n");
            eq(50, c.getInt("raft.heartbeat", 150));
            eq(150, c.getInt("raft.election.min", 150));
            eq(1500L, c.getLong("files.put.timeout", 3000L));
            eq("8080", c.getString("web.port", "0"));
            eq(1, c.withPrefix("raft.").size());
            check(c.has("vr.heartbeat"), "vr.heartbeat");
            check(!c.has("vr.viewchange.timeout"), "vr.viewchange.timeout");
        });
        test("config: consensus.algorithm ya no existe (se ignora)", () -> {
            ClusterConfig c = parse("consensus.algorithm=raft\nnode.1=a:1:2:3\n");
            eq(1, c.nodes.size());
        });
        test("config: errores claros", () -> {
            rejects("node.1=a:1:2\n", "puertoArchivos");
            rejects("node.1=a:1:2:3:4\n", "puertoArchivos");
            rejects("node.x=a:1:2:3\n", "node.x");
            rejects("node.1=a:1:2:zz\n", "puerto inválido");
            rejects("node.1=a:1:2:70000\n", "fuera de rango");
            rejects("client.connect.timeout=3000\n", "no hay nodos");
            try {
                parse("node.1=a:1:2:3\nraft.heartbeat=abc\n").getInt("raft.heartbeat", 1);
                check(false, "debía fallar");
            } catch (IOException e) {
                check(e.getMessage().contains("raft.heartbeat"), e.getMessage());
            }
        });
    }
}
