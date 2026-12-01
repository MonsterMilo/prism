package prism.api.event;

/** A packet the game is sending to the server. Usually the network thread. Cancel to stop it. */
public final class PacketSendEvent extends PacketEvent {
    public PacketSendEvent(Object packet) { super(packet); }

    public PacketSendEvent(Object packet, java.util.function.Function<Class<?>, String> names) { super(packet, names); }
}
