package prism.api.tab;

import java.util.UUID;

/** One row for {@link TabList#rows}: a player, or a line of text (a heading or a divider). */
public final class TabRow {
    private final UUID player;
    private final String text;

    private TabRow(UUID player, String text) {
        this.player = player;
        this.text = text;
    }

    /** A player, shown the way the game shows them. Left out while the server doesn't list them. */
    public static TabRow player(UUID player) { return player(player, null); }

    /**
     * A player shown as {@code text} ({@code §} colours; null: the way the game shows them). With a
     * text the row stays when the server stops listing them, without their head and ping.
     */
    public static TabRow player(UUID player, String text) {
        if (player == null) throw new IllegalArgumentException("player is null");
        return new TabRow(player, text);
    }

    /** A line of text ({@code §} colours); "" is a blank row. */
    public static TabRow line(String text) { return new TabRow(null, text == null ? "" : text); }

    /** The player, or null for a line of text. */
    public UUID player() { return player; }

    /** The text; null for a player shown the way the game shows them. */
    public String text() { return text; }

    @Override public String toString() { return player == null ? "line " + text : player + (text == null ? "" : " " + text); }
}
