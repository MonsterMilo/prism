package prism.api;

/**
 * Read from {@code plugin.properties} inside the plugin jar:
 *
 * <pre>
 * id=example                  # required: lowercase letters, digits, - or _
 * main=example.ExamplePlugin  # required: the class implementing Plugin
 * name=Example
 * version=1.0.0
 * description=Shows a timer   # one line, shown in the menu and the app
 * prism=0.6.0                 # the oldest Prism it works with
 * icon=dice                   # its icon in the menu and the app: a name from Prism's icon set,
 *                             # or a PNG in the jar (icon=icon.png); see docs/PLUGINS.md
 * </pre>
 *
 * Made by Prism from plugin.properties; plugins never construct it.
 */
public final class PluginInfo {
    private final String id, name, version, main, description, prism, icon;

    /** @deprecated Prism uses the full constructor. */
    @Deprecated
    public PluginInfo(String id, String name, String version, String main) {
        this(id, name, version, main, "", "");
    }

    /** @deprecated Prism uses the full constructor. */
    @Deprecated
    public PluginInfo(String id, String name, String version, String main, String description, String prism) {
        this(id, name, version, main, description, prism, "");
    }

    public PluginInfo(String id, String name, String version, String main, String description, String prism, String icon) {
        this.icon = icon == null ? "" : icon;
        this.id = id;
        this.name = name;
        this.version = version;
        this.main = main;
        this.description = description == null ? "" : description;
        this.prism = prism == null ? "" : prism;
    }

    public String id() { return id; }
    public String name() { return name; }
    public String version() { return version; }
    public String main() { return main; }

    /** One line about what it does, "" if none. */
    public String description() { return description; }

    /** The oldest Prism version it works with, "" if not given. */
    public String minPrism() { return prism; }

    /** The {@code icon} line: an icon name, a PNG's path in the jar, or "" for the default icon. */
    public String icon() { return icon; }

    @Override
    public String toString() { return name + " " + version; }
}
