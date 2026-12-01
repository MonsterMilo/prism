package prism.api.game;

import java.util.List;

/** The scoreboard on the right side of the screen. */
public interface Sidebar {
    /** The title, with {@code §} colour codes. */
    String title();

    /** The lines from top to bottom, as shown (team prefix and suffix included), with {@code §} colour codes. */
    List<String> lines();
}
