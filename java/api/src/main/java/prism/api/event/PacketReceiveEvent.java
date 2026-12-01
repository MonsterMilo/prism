package prism.api.event;

/** A packet from the server, before the game handles it. Network thread. Cancel to hide it from the game. */
public final class PacketReceiveEvent extends PacketEvent {
    public PacketReceiveEvent(Object packet) { super(packet); }

    public PacketReceiveEvent(Object packet, java.util.function.Function<Class<?>, String> names) { super(packet, names); }
}
