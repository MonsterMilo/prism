package prism.api.game;

import java.util.List;

/** The world you're in. */
public interface World {
    /** Every player the game knows of nearby, you included. */
    List<Player> players();

    /** The player with this name nearby (any case), or null. */
    Player player(String name);

    /** -1 nether, 0 overworld, 1 end. */
    int dimension();

    /** Time of day in ticks: 0 sunrise, 6000 noon, 12000 sunset, 18000 midnight (counts up past 24000). */
    long time();
}
