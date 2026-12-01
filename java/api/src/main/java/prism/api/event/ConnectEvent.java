package prism.api.event;

/** The game joined a server ("host:port"); server list pings don't count. Network thread. */
public final class ConnectEvent {
    private final String address;

    public ConnectEvent(String address) { this.address = address; }

    public String address() { return address; }
}
