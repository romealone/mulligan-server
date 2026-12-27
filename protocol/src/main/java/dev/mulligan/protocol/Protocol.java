package dev.mulligan.protocol;

/**
 * Protocol constants.
 *
 * <p>The client never links the rules engine. It only ever speaks this protocol to a
 * game host, whether that host is in the same process (solo), in a friend's client
 * (hosted table) or in a container on the server (dedicated table).
 */
public final class Protocol {
    private Protocol() {}

    /** Bump on any breaking change to message shapes. Checked in the handshake. */
    public static final int VERSION = 4;

    /** Default port for a game host accepting direct connections. */
    public static final int DEFAULT_HOST_PORT = 47100;

    /** Port the relay server listens on unless told otherwise. */
    public static final int DEFAULT_RELAY_PORT = 47101;

    /** Maximum size of one encoded frame. Protects hosts and relays from hostile peers. */
    public static final int MAX_FRAME_BYTES = 1 << 20;
}
