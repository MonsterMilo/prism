package prism.api.game;

import java.util.List;

/** The scoreboard on the right side of the screen. */
public interface Sidebar {
    /** The title, with {@code §} colour codes. */
    String title();

    /** The lines from top to bottom, as shown (team prefix and suffix included), with {@code §} colour codes. */
    List<String> lines();

    /**
     * True for a Hypixel lobby's sidebar, whose title can name the game ("BED WARS") like a game's
     * does: it shows your own progress (Level, Progress, Tokens, Coins, ...), which games don't.
     * For when Hypixel's Mod API hasn't said where you are yet (Prism loaded in a lobby).
     */
    default boolean lobby() {
        for (String line : lines()) {
            String l = line.replaceAll("\u00A7.", "").trim().toUpperCase(java.util.Locale.ROOT);
            for (String mark : LOBBY_LINES) if (l.startsWith(mark)) return true;
        }
        return false;
    }

    /** How a lobby sidebar's lines start (upper case, without colours). */
    String[] LOBBY_LINES = {"LEVEL:", "YOUR LEVEL:", "PROGRESS:", "TOKENS:", "COINS:", "SOULS:", "ACHIEVEMENTS:", "RANK:", "HYPIXEL LEVEL:"};
}
