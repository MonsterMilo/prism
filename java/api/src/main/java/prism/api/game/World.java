package prism.api.game;

import java.util.List;

/** The world you're in. */
public interface World {
    /** Every player the game knows of nearby, you included (and servers' fake players, see {@link Player#inTabList()}). */
    List<Player> players();

    /** Everything the game has loaded around you (players too), in no particular order. */
    List<Entity> entities();

    /** The block at a position; {@code "minecraft:air"} where nothing is loaded. */
    Block blockAt(int x, int y, int z);

    /** The player with this name nearby (any case), or null. */
    Player player(String name);

    /** -1 nether, 0 overworld, 1 end. */
    int dimension();

    /** Time of day in ticks: 0 sunrise, 6000 noon, 12000 sunset, 18000 midnight (counts up past 24000). */
    long time();
}
