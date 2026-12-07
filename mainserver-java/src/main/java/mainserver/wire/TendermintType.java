package mainserver.wire;

/** Tramas de Tendermint, rango 0x60-0x6F (docs/tendermint.md §4). Solo los números. */
public final class TendermintType {
    private TendermintType() {}

    public static final int FIRST = 0x60, LAST = 0x6F;

    public static final int PROPOSAL = 0x60;
    public static final int PREVOTE = 0x61;
    public static final int PRECOMMIT = 0x62;
    public static final int TX = 0x63;
    public static final int BLOCK_REQ = 0x64;
    public static final int BLOCK_RESP = 0x65;
}
