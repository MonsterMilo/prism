package prism.core.menu;

import java.util.List;

import prism.api.settings.Settings;

/** What the menu shows: Prism's own page, then one page per plugin. Implemented by the core. */
public interface MenuModel {
    List<Page> pages();

    String version();

    /** LWJGL key code that opens and closes the menu. */
    int menuKey();

    /** Background opacity, 0..1. */
    float opacity();

    /** The colour theme's name (see {@link Theme}). */
    default String theme() { return "Classic"; }

    /** The layout: "Sidebar" (pages on the left, a window in the middle) or "Drawer" (a panel on the right). */
    default String layout() { return "Sidebar"; }

    /** The layout names, for the Layout setting; the first is the default. */
    String[] LAYOUTS = {"Sidebar", "Drawer"};

    /** The id of the Get plugins page (the drawer opens it from its footer). */
    String CATALOG = "catalog";

    interface Page {
        String id();

        String title();

        /** Shown under the title: description or version. */
        String subtitle();

        /** Plugins can be switched off; Prism's own page can't. */
        boolean toggleable();

        boolean enabled();

        /** Why it isn't running, or null. */
        String error();

        void setEnabled(boolean on);

        /** Null while the plugin is off. */
        Settings settings();

        void press(String key);

        /** Sets a value from text (choices by name). Throws IllegalArgumentException if it doesn't fit. */
        void setText(String key, String text);

        /** Adds a pasted URL to a list of the player's own sources. Throws IllegalArgumentException with what's wrong. */
        default void addSource(String key, String url) { throw new IllegalArgumentException("can't add sources here"); }

        /** Takes a source the player added out again; null for rows that aren't one. */
        default Runnable remover(String key) { return null; }

        /** Puts every setting back to its default (keys stay). */
        default void reset() {}

        /** Cards with a button each, shown instead of settings (the plugin catalog); null for settings. */
        default List<Card> cards() { return null; }

        /** A line above the cards (loading, couldn't load), or null. */
        default String note() { return null; }

        /** The Sources and keys page's rows, shown instead of settings; null for other pages. */
        default List<SourceRow> sources() { return null; }

        /** Sources and keys: saves a pasted key ("" removes it). */
        default void setKey(String id, String key) {}

        /** Sources and keys: turns a source on or off. */
        default void setSource(String id, boolean on) {}

        /** Sources and keys: tests one key, or every key when id is null. */
        default void testKey(String id) {}

        /** The sidebar group it's listed under ("Built-in", "Plugins"), or null for none. */
        default String group() { return null; }

        /** The page's icon: a name from Prism's icon set (prism/icons.txt), or null for the page's usual one. */
        default String icon() { return null; }

        /** A plugin's own icon picture (icon=<file>.png), drawn in place of a named icon; null if none. */
        default java.awt.image.BufferedImage iconImage() { return null; }
    }

    /** The id of the Sources and keys page. */
    String SOURCES = "prism.sources";

    /** One source on the Sources and keys page. Keys themselves are never here, only whether one is set. */
    final class SourceRow {
        public final String id, label, what, host, status, users;
        /** What each plugin uses it for (plugin name -> what): a plugin's own page shows its own. */
        public final java.util.Map<String, String> whats;
        public final boolean needsKey, hasKey, enabled, canTest;
        /** The last test: true works, false failed, null not tested. */
        public final Boolean ok;

        public SourceRow(String id, String label, String what, String host, boolean needsKey, boolean hasKey, boolean enabled,
                         boolean canTest, Boolean ok, String status, String users, java.util.Map<String, String> whats) {
            this.whats = whats == null ? java.util.Collections.<String, String>emptyMap() : whats;
            this.id = id;
            this.label = label;
            this.what = what;
            this.host = host;
            this.needsKey = needsKey;
            this.hasKey = hasKey;
            this.enabled = enabled;
            this.canTest = canTest;
            this.ok = ok;
            this.status = status;
            this.users = users;
        }
    }

    /** One card on a {@link Page#cards()} page: a title, two lines and a button. */
    final class Card {
        public final String id, title, subtitle, text, button;
        /** Null when the button can't be pressed right now (installed, needs a newer Prism). */
        public final Runnable press;
        /** Shown in red under the text (why the last install failed), or null. */
        public final String error;

        public Card(String id, String title, String subtitle, String text, String button, Runnable press, String error) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
            this.text = text;
            this.button = button;
            this.press = press;
            this.error = error;
        }
    }
}
