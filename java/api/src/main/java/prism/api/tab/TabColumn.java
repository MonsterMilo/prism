package prism.api.tab;

import java.util.UUID;

/** One column in the tab list. Safe to use from any thread. */
public interface TabColumn {
    String id();

    String heading();

    /** What one player's cell shows, with {@code §} colours; null or "" empties it. */
    void set(UUID player, String text);

    /** What the cell shows, or null. */
    String get(UUID player);

    /** Empties every cell (the column hides until something is set again). */
    void clear();

    /** Takes the column out of the tab list. */
    void remove();
}
