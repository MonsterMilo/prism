package prism.api.settings;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import prism.api.Subscription;
import prism.api.source.Source;

/**
 * One saved setting. Values are saved to the Prism folder and survive restarts; the player can
 * change them in the desktop app and the in-game menu. {@link #get()} is cheap and safe from any thread.
 */
public interface Setting<T> {
    /** Unique within the plugin, e.g. {@code "hud.enabled"} (section key, dot, setting key). */
    String key();

    String label();

    /** One line explaining what it does, "" if none. */
    String description();

    SettingType type();

    T get();

    /**
     * Changes and saves the value. Sliders are clamped to their range and step; an invalid value
     * (an unknown choice, null) throws IllegalArgumentException.
     */
    void set(T value);

    T defaultValue();

    default void reset() { set(defaultValue()); }

    /** Sets the description shown under the label. Returns this setting, for chaining. */
    Setting<T> describe(String description);

    /**
     * Runs {@code listener} with the new value whenever it changes (from the plugin, the menu or
     * the desktop app). Runs on the client thread. Removed when the plugin is disabled.
     */
    Subscription onChange(Consumer<? super T> listener);

    /**
     * Greys this setting out while {@code parent} (a toggle of the same plugin) is off, in the menu
     * and the app. The value is kept; check {@link #active()} where it matters. Returns this.
     */
    default Setting<T> needs(Setting<Boolean> parent) { return this; }

    /** Greys this setting out while the player has {@code source} turned off. Returns this. */
    default Setting<T> needs(Source source) { return this; }

    /** False while a toggle or source it {@link #needs} (or one of theirs) is off. */
    default boolean active() { return true; }

    /**
     * {@link Section#livePicks}: the options shown now (plus whatever is picked). Safe from any thread.
     * Returns this.
     */
    default Setting<T> options(java.util.List<String> options) { throw new UnsupportedOperationException("only live picks have options to change"); }

        /** Sliders: smallest value. */
    default double min() { return 0; }

    /** Sliders: largest value. Picks: the most that can be picked. */
    default double max() { return 0; }

    /** Sliders: step between values (1 for whole numbers). */
    default double step() { return 0; }

    /** Choices and picks: the saved values, in order. */
    default List<String> options() { return Collections.emptyList(); }

    /** Choices: what each option is shown as (same order as {@link #options()}). */
    default List<String> optionLabels() { return options(); }

    /** Columns: each option's heading, group and sample cells (same order as {@link #options()}). */
    default List<ColumnOption> columnOptions() { return Collections.emptyList(); }
}
