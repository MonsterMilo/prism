package prism.api.game;

import java.util.List;

/** A stack of items, as it was when it was read. */
public interface Item {
    /** The item's id, e.g. {@code "minecraft:diamond_sword"}. */
    String id();

    int count();

    /** The damage or variant value (e.g. the colour of wool). */
    int damage();

    /** The name shown when hovering it, with {@code §} colour codes (a custom name if it has one). */
    String name();

    boolean enchanted();

    /** The lines under the name when hovering it, with {@code §} colour codes; empty if none. */
    List<String> lore();
}
