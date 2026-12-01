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
 * </pre>
 */
public final class PluginInfo {
    private final String id, name, version, main, description, prism;

    public PluginInfo(String id, String name, String version, String main) {
        this(id, name, version, main, "", "");
    }

    public PluginInfo(String id, String name, String version, String main, String description, String prism) {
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

    @Override
    public String toString() { return name + " " + version; }
}
