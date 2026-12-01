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
    default String theme() { return "Frost"; }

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
    }
}
