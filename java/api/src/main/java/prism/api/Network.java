package prism.api;

/**
 * The connection to the server. Packets are the game's own packet objects; build them with the
 * game's class loader ({@link Game#classLoader()}). Their class and member names depend on the
 * client: MCP names on Lunar ({@code net.minecraft.network.play.client.C01PacketChatMessage}), SRG
 * member names on Forge, and obfuscated names on vanilla ({@code ie}). {@link
 * prism.api.event.PacketEvent#name()} gives the MCP class name on every client.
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
