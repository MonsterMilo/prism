package prism.api.tab;

import java.util.UUID;
import java.util.function.ToDoubleFunction;

/**
 * Columns in the game's tab list, between the names and the ping, with their headings on a row
 * on top. Columns show in the order plugins add them, and only once a cell has something in it;
 * until then the tab list is the game's own.
 *
 * <pre>{@code
 * TabColumn fkdr = ctx.tab().column("fkdr", "FKDR");
 * fkdr.set(player.uuid(), "§a3.21");
 * }</pre>
 */
public interface TabList {
    /** The column with this id, added after the others if it's new. */
    TabColumn column(String id, String heading);

    /**
     * Sorts players within each team, highest score first; NaN keeps a player in the server's
     * order, below the scored ones. {@code null} goes back to the server's order. When two
     * plugins sort, the last one to call this wins; when it stops, the one before sorts again.
     */
    void sortBy(ToDoubleFunction<UUID> score);
}
