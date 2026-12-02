package prism.api.nametag;

import java.util.UUID;

/** One line above players' name tags. Safe to use from any thread. */
public interface NametagLine {
    String id();

    /** What shows above one player's name, with {@code §} colours; null or "" shows nothing. */
    void set(UUID player, String text);

    /** What shows for this player, or null. */
    String get(UUID player);

    /** Empties the line for everyone. */
    void clear();

    /** Takes the line away. */
    void remove();
}
