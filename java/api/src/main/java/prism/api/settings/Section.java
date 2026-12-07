package prism.api.settings;

import java.util.List;

/**
 * A titled group of settings. Each method adds a setting (or returns the one already added under
 * that key) and loads its saved value.
 */
public interface Section {
    String key();

    String label();

    /** The line shown under the section title, "" if none. */
    default String description() { return ""; }

    /**
     * Column names when the section is shown as a table of toggles (alert routes), empty for a
     * normal section. A table's toggles come row by row, one per column, each labelled
     * "Row: Column".
     */
    default java.util.List<String> columns() { return java.util.Collections.emptyList(); }

    /** Sets the line shown under the section title. Returns this section. */
    Section describe(String description);

    /** True when the section starts folded: only its title shows, with a button to show the settings. */
    default boolean folded() { return false; }

    /** Folds the section (for settings few players need). Returns this section. */
    default Section fold() { return this; }

    /** How a section's settings are laid out. Every layout saves the same values; only the look changes. */
    enum Layout {
        /** A row per setting: label, description under it, control on the right. */
        LIST,
        /** A row per setting on one line; the description shows when the mouse is over it. For long lists of short settings. */
        COMPACT,
        /**
         * Toggles as small tiles side by side, a few per line; the description shows when the mouse is
         * over one. For many on/off switches of the same kind (checks, alerts). Other settings in the
         * section show as compact rows under the tiles.
         */
        TILES
    }

    /** The section's layout, {@link Layout#LIST} unless set. */
    default Layout layout() { return Layout.LIST; }

    /** Sets the section's layout. Returns this section. */
    default Section layout(Layout layout) { return this; }

    Setting<Boolean> toggle(String key, String label, boolean defaultValue);

    /** Whole numbers from min to max. */
    Setting<Integer> slider(String key, String label, int defaultValue, int min, int max);

    /** Decimal numbers from min to max in steps of {@code step} (e.g. 0.05). */
    Setting<Double> slider(String key, String label, double defaultValue, double min, double max, double step);

    /**
     * One of an enum's constants, saved by name. Shown with {@code toString()}, or, if that isn't
     * overridden, the name made readable ({@code TOP_LEFT} shows as "Top left").
     */
    <E extends Enum<E>> Setting<E> choice(String key, String label, E defaultValue);

    /** One of a list of strings. */
    Setting<String> choice(String key, String label, String defaultValue, String... options);

    Setting<String> text(String key, String label, String defaultValue);

    /** A key binding: LWJGL key code (as in {@code KeyEvent.key()}), 0 for none. */
    Setting<Integer> key(String key, String label, int defaultKey);

    /** A colour, 0xAARRGGBB. */
    Setting<Integer> color(String key, String label, int defaultArgb);

    /** A button. {@code action} runs on the client thread when it's pressed. */
    Setting<Void> button(String key, String label, Runnable action);

    /**
     * A source's on switch and key box, linked to the same ones on Sources and keys (a key typed in
     * either place is the same key). Its key is "source-" plus the source's id.
     */
    Setting<Void> source(prism.api.source.Source source);

    /**
     * Lets the player add their own web sources under the built-in ones: a box to paste a URL into,
     * then a source row for each URL added (its switch and key box, and a Remove button). The URL says
     * what to ask with {@code placeholders} (e.g. {@code "{nick}"}), and {@code {key}} where the key
     * pasted for it goes. Get each URL's source with {@link prism.api.source.Sources#custom}.
     *
     * <pre>{@code
     * Setting<List<String>> mine = section.customSources("custom", "Your sources", "Nick lookups", "{nick}");
     * for (String url : mine.get()) {
     *     Source s = ctx.sources().custom(url, "Nick lookups");
     *     s.get(Sources.path(url).replace("{nick}", nick)).thenAccept(...);
     * }
     * }</pre>
     *
     * @param what         what they're used for, one short line (shown on each source's row)
     * @param placeholders what a URL may ask with; it needs at least one of them
     */
    Setting<List<String>> customSources(String key, String label, String what, String... placeholders);

    /**
     * Up to {@code max} of {@code options}, in the order the player picked them: shown as one row of
     * chips (click to add at the end, click again to take out) instead of a choice per slot.
     */
    Setting<List<String>> picks(String key, String label, int max, List<String> defaults, String... options);

    /**
     * Picks whose options change while the game runs (e.g. who's in your party): starts with none, and
     * {@link Setting#options} sets them. Any short name can be picked, and what's picked stays a chip
     * (and picked) when it's no longer an option. Needs Prism 0.52.0.
     */
    default Setting<List<String>> livePicks(String key, String label, int max) { throw new UnsupportedOperationException("needs Prism 0.52.0"); }

    /**
     * Tab list columns: like {@link #picks}, but shown as an example tab list where the player drags
     * columns into order, removes them, and adds more from a list grouped by {@link ColumnOption#group()}.
     * The value is the picked options' labels, left to right.
     */
    Setting<List<String>> columns(String key, String label, int max, List<String> defaults, List<ColumnOption> options);
}
