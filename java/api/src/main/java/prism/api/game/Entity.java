package prism.api.game;

import java.util.UUID;

/** Anything in the world: players, mobs, dropped items, armour stands... as it was when read. */
public interface Entity {
    /** The id the server gave this entity; it changes on every world change. */
    int entityId();

    UUID uuid();

    /**
     * What it is, e.g. {@code "Player"}, {@code "Item"} (a dropped item), {@code "ArmorStand"},
     * {@code "Villager"}, {@code "Arrow"}; {@code "Unknown"} for the few the game doesn't name.
     */
    String type();

    double x();

    double y();

    double z();

    /** Where it faces: degrees, 0 = south, 90 = west. */
    float yaw();

    /** Degrees, -90 = straight up, 90 = straight down. */
    float pitch();

    boolean invisible();

    /** The name tag above it, with {@code §} colour codes (servers use these for holograms); empty if none. */
    String customName();

    /** For a dropped item ({@code "Item"}): the items; null for everything else. */
    Item item();

    /** Distance to a point, in blocks. */
    default double distanceTo(double x, double y, double z) {
        double dx = x() - x, dy = y() - y, dz = z() - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Distance to another entity, in blocks. */
    default double distanceTo(Entity other) { return distanceTo(other.x(), other.y(), other.z()); }
}
