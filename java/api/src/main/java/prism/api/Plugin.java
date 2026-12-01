package prism.api;

/**
 * Entry point of a Prism plugin. The class named by {@code main} in the plugin's
 * {@code plugin.properties} must implement this and have a public no-argument constructor.
 */
public interface Plugin {
    /**
     * Called once when the plugin is loaded (also after every hot reload). Runs on a Prism thread,
     * never the game's client thread: register handlers, commands and settings here, and use
     * {@code ctx.scheduler().runOnClientThread(...)} for anything that reads the game.
     */
    void onEnable(PluginContext ctx) throws Exception;

    /**
     * Called before the plugin is unloaded, on a Prism thread (never the client thread, so don't wait
     * for it here). Subscriptions and tasks are cleaned up automatically.
     */
    default void onDisable() throws Exception {}
}
