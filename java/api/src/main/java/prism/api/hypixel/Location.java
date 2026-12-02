package prism.api.hypixel;

/**
 * Where you are on Hypixel, as its Mod API says. Comes with every server change, so it's right in
 * lobbies, pregame and games alike.
 */
public final class Location {
    private final String server, type, lobby, mode, map;

    public Location(String server, String type, String lobby, String mode, String map) {
        this.server = server;
        this.type = type;
        this.lobby = lobby;
        this.mode = mode;
        this.map = map;
    }

    /** The server's name, like {@code "mini123AB"}. */
    public String server() { return server; }

    /** The game, like {@code "BEDWARS"}, {@code "SKYWARS"} or {@code "DUELS"}; null in limbo. */
    public String type() { return type; }

    /** The lobby's name ({@code "bedwarslobby12"}) while you're in a lobby, else null. */
    public String lobby() { return lobby; }

    /** The mode, like {@code "BEDWARS_EIGHT_TWO"} or {@code "LOBBY"}; null when there's none. */
    public String mode() { return mode; }

    /** The map's name in a game, else null. */
    public String map() { return map; }

    /** True in a game (pregame included), not in a lobby. */
    public boolean inGame() { return lobby == null && mode != null && !"LOBBY".equals(mode); }

    /** True when {@link #type()} is {@code type} (any case). */
    public boolean is(String type) { return this.type != null && this.type.equalsIgnoreCase(type); }

    @Override
    public String toString() {
        return "Location[" + server + " " + type + (lobby != null ? " lobby " + lobby : "") + (mode != null ? " " + mode : "")
                + (map != null ? " on " + map : "") + "]";
    }
}
