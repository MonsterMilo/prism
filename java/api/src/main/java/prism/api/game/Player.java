package prism.api.game;

import java.util.List;

/** A player in the world (or you, see {@link LocalPlayer}), as they were when read. */
public interface Player extends Entity {
    String name();

    /** Health in half hearts (20 = full). Servers may not send other players' real health (Hypixel doesn't). */
    float health();

    boolean onGround();

    boolean sneaking();

    boolean sprinting();

    /** The item in their hand, or null. */
    Item heldItem();

    /** Their armour: helmet, chestplate, leggings, boots; null where there's none. Always 4 entries. */
    List<Item> armor();

    /** Their scoreboard team, or null. */
    Team team();

    /**
     * Whether they're in the tab list. Servers add fake players for NPCs and holograms, which usually
     * aren't. To tell real players apart, use {@link #npc()}.
     */
    boolean inTabList();

    /**
     * Whether this is a player the server made up (an NPC, a hologram, an anticheat bot) rather than a
     * real person: not in the tab list, or shaped like Hypixel's NPCs (a version 2 UUID and a random
     * 10-character name), which Hypixel lists in the tab list for a few seconds.
     */
    boolean npc();

    /** Distance to another player, in blocks. */
    default double distanceTo(Player other) { return distanceTo(other.x(), other.y(), other.z()); }
}
