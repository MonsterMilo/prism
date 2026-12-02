package prism.api;

/**
 * The connection to the server. Packets are the game's own packet objects. Their names depend on
 * the client (MCP names on Lunar, SRG member names on Forge, obfuscated names on vanilla), so find
 * their classes and members with {@link Game#gameClass}, {@link Game#field} and {@link Game#method}.
 * {@link prism.api.event.PacketEvent#name()} gives the MCP class name on every client.
 */
public interface Network {
    boolean connected();

    /** "host:port" of the current server, or null. */
    String serverAddress();

    /** Sends a packet to the server. Plugins don't see it as a PacketSendEvent. */
    void send(Object packet);

    /** Hands a packet to the game as if the server sent it. Plugins don't see it as a PacketReceiveEvent. */
    void receive(Object packet);
}
