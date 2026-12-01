package prism.api.event;

/** Base of the packet events. Runs on the network thread: use the scheduler for game state. */
public abstract class PacketEvent extends Cancellable {
    private Object packet;
    private final java.util.function.Function<Class<?>, String> names;

    protected PacketEvent(Object packet) { this(packet, null); }

    /** {@code names}: how the client names packet classes (vanilla's are obfuscated), or null for their own names. */
    protected PacketEvent(Object packet, java.util.function.Function<Class<?>, String> names) {
        this.packet = packet;
        this.names = names;
    }

    /** The game's packet object. */
    public Object packet() { return packet; }

    /** Class name without the package, e.g. "S02PacketChat" (the same on every client, vanilla too). */
    public String name() { return names == null ? packet.getClass().getSimpleName() : names.apply(packet.getClass()); }

    /** Replaces the packet with another one (of any type). */
    public void replace(Object packet) {
        if (packet == null) throw new IllegalArgumentException("use cancel() to drop a packet");
        this.packet = packet;
    }
}
