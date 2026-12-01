package prism.api.game;

import java.util.UUID;

/** A line of the tab list (everyone on the server, or what the server chooses to list). */
public interface TabEntry {
    String name();

    UUID uuid();

    /** The name as the tab list shows it, with team prefix and suffix and {@code §} colour codes. */
    String displayName();

    /** Ping in milliseconds, as the server reports it. */
    int ping();

    GameMode gameMode();

    /** Their scoreboard team, or null. */
    Team team();
}
