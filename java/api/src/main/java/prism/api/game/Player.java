package prism.api.game;

import java.util.List;
import java.util.UUID;

/** A player in the world (or you, see {@link LocalPlayer}), as they were when read. */
public interface Player {
    String name();

    UUID uuid();

    /** The id the server gave this entity; it changes on every world change. */
    int entityId();

    double x();

    double y();

    double z();

    /** Where they look: degrees, 0 = south, 90 = west. */
    float yaw();

    /** Where they look: degrees, -90 = straight up, 90 = straight down. */
    float pitch();

    /** Health in half hearts (20 = full). Servers may not send other players' real health. */
    float health();

    boolean onGround();

    boolean sneaking();

    boolean sprinting();

    boolean invisible();

    /** The item in their hand, or null. */
    Item heldItem();

    /** Their armour: helmet, chestplate, leggings, boots; null where there's none. Always 4 entries. */
    List<Item> armor();

    /** Their scoreboard team, or null. */
    Team team();

    /** Distance to a point, in blocks. */
    default double distanceTo(double x, double y, double z) {
        double dx = x() - x, dy = y() - y, dz = z() - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Distance to another player, in blocks. */
    default double distanceTo(Player other) { return distanceTo(other.x(), other.y(), other.z()); }
}
