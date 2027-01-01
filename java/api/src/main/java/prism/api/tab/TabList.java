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
     * Text shown right after a player's name in the tab list ({@code §} colours, e.g.
     * {@code " §c[NICK]"}); null or "" takes it away. Labels from several plugins show in the
     * order they were first set.
     */
    void label(UUID player, String text);

    /**
     * Small icons shown after a player's name (and after every plugin's {@link #label}), at most 8;
     * none takes them away. Names {@link #hasIcon} doesn't know are left out.
     *
     * <pre>{@code ctx.tab().icons(uuid, TabIcon.of("alert-decagram", 0xFF0000));}</pre>
     */
    default void icons(UUID player, TabIcon... icons) {}

    /** Whether Prism has an icon with this name ({@code mdi-} in front is fine). */
    default boolean hasIcon(String name) { return false; }

    /**
     * Shades a player's row in the tab list, as an ARGB colour (keep it see-through, like
     * {@code 0x66FF5555}); 0 takes it away. When several plugins shade one row, the first one's shows.
     */
    void rowColor(UUID player, int argb);

    /**
     * Sorts players within each team, highest score first; NaN keeps a player in the server's
     * order, below the scored ones. {@code null} goes back to the server's order. When two
     * plugins sort, the last one to call this wins; when it stops, the one before sorts again.
     */
    void sortBy(ToDoubleFunction<UUID> score);

    /**
     * Lines under the server's footer at the bottom of the tab list ({@code §} colours, {@code \n}
     * between lines); null or "" takes them away. Several plugins' lines show in the order they were
     * first set.
     */
    void footer(String text);

    /**
     * Lines above the players, centred under the server's header ({@code §} colours, {@code \n} between
     * lines); null or "" takes them away. Several plugins' lines show in the order they were first set.
     */
    default void header(String text) {}

    /**
     * Text at the left of the row with the columns' headings, above the names ({@code §} colours); null
     * or "" takes it away. The last plugin to set one decides.
     */
    default void title(String text) {}

    /**
     * Hides the server's footer lines (at the bottom of the tab list) that {@code line} says yes to; it
     * gets each line's plain text, without colours. Null shows them all again. Every plugin's rule applies.
     */
    default void hideFooterLines(java.util.function.Predicate<String> line) {}

    /**
     * Hides the server's header lines (at the top of the tab list) that {@code line} says yes to; it
     * gets each line's plain text, without colours. Null shows them all again. Every plugin's rule applies.
     */
    default void hideHeaderLines(java.util.function.Predicate<String> line) {}

    /**
     * Shows or hides players' heads in the tab list. They're hidden while any plugin hides them.
     */
    default void heads(boolean shown) {}

    /** Shows or hides the ping bars in the tab list. They're hidden while any plugin hides them. */
    default void ping(boolean shown) {}

    /**
     * The tab list's background opacity in percent, 0 to 100 (100 is the game's own). Text and
     * plugins' row shades stay as they are. The last plugin to call this decides.
     */
    default void opacity(int percent) {}

    /**
     * Shows only these rows, in this order, instead of everyone the server lists (at most 80).
     * Columns, labels and row shades still apply; {@link #sortBy} doesn't. Null or an empty list
     * shows everyone again. When two plugins set rows, the last one to call this wins; when it
     * stops, the one before shows its rows again. Safe to call from any thread.
     *
     * <pre>{@code
     * ctx.tab().rows(Arrays.asList(TabRow.player(me), TabRow.line("§7Opponents"), TabRow.player(them)));
     * }</pre>
     */
    default void rows(java.util.List<TabRow> rows) {}
}
