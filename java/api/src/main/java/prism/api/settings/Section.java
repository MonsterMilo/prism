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
     * Up to {@code max} of {@code options}, in the order the player picked them: shown as one row of
     * chips (click to add at the end, click again to take out) instead of a choice per slot.
     */
    Setting<List<String>> picks(String key, String label, int max, List<String> defaults, String... options);

    /**
     * Tab list columns: like {@link #picks}, but shown as an example tab list where the player drags
     * columns into order, removes them, and adds more from a list grouped by {@link ColumnOption#group()}.
     * The value is the picked options' labels, left to right.
     */
    Setting<List<String>> columns(String key, String label, int max, List<String> defaults, List<ColumnOption> options);
}
