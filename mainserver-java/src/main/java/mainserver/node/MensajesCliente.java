package mainserver.node;

import java.util.List;
import mainserver.config.ClusterConfig;
import mainserver.wire.Sobre;
import mainserver.wire.WireWriter;

/**
 * Cargas que arma el nodo para los clientes (interfaces.md §2). Separadas del puerto de clientes para probarlas
 * contra los ejemplos en hexadecimal del contrato. Sin estado.
 */
public final class MensajesCliente {
    private MensajesCliente() {}

    /** {@code CLIENT_WELCOME}: id propio, líder conocido, índice confirmado y la lista de instancias. */
    public static byte[] welcome(long reqId, int idNodo, int idLider, long indice, List<ClusterConfig.NodeAddress> nodos) {
        WireWriter w = new WireWriter().u64(reqId).u8(idNodo).u8(idLider).u64(indice).u16(nodos.size());
        for (ClusterConfig.NodeAddress n : nodos) w.u8(n.id).str(n.host).u16(n.clientPort).u16(n.filesPort);
        return w.toBytes();
    }

    public static byte[] subscribeOk(long reqId, long indice) {
        return new WireWriter().u64(reqId).u64(indice).toBytes();
    }

    /** {@code CATALOG}: {@code reqId} seguido del cuerpo de {@link MaquinaEstados#catalogo()}. */
    public static byte[] catalog(long reqId, byte[] cuerpo) {
        return new WireWriter().u64(reqId).raw(cuerpo).toBytes();
    }

    public static byte[] error(int codigo, long reqId, String mensaje) {
        return Node.error(codigo, reqId, mensaje);
    }

    /**
     * Comprobación previa de {@code SUBMIT} (interfaces.md §2.2): {@code true} si un cliente puede proponer esa
     * entrada. {@code DETECTION} solo sintética (instancia 0 y cámara 0); {@code PERSON_ADD}, {@code MODEL_ACTIVE} e
     * {@code INSTANCE_*} no. Un tipo desconocido sí pasa: la máquina de estados lo rechaza con su resultado.
     */
    public static boolean permitidaAClientes(Sobre s) {
        switch (s.tipo()) {
            case MaquinaEstados.DETECTION: {
                byte[] c = s.cuerpo();
                return c.length >= 3 && c[0] == 0 && c[1] == 0 && c[2] == 0;
            }
            case MaquinaEstados.PERSON_ADD:
            case MaquinaEstados.MODEL_ACTIVE:
            case MaquinaEstados.INSTANCE_DOWN:
            case MaquinaEstados.INSTANCE_UP:
                return false;
            default:
                return true;
        }
    }
}
