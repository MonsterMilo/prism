package prism.api;

import java.nio.file.Path;

/** Everything a plugin gets from Prism. One context per plugin, valid until it is disabled. */
public interface PluginContext {
    PluginInfo info();

    Logger log();

    /** Subscriptions made here are removed when the plugin is disabled. */
    EventBus events();

    /** Tasks scheduled here are cancelled when the plugin is disabled. */
    Scheduler scheduler();

    /** The game Prism is injected into. */
    Game game();

    /** The connection to the server: send and receive packets. */
    Network network();

    /** Chat commands. Registrations are removed when the plugin is disabled. */
    Commands commands();

    /** Saved settings, editable by the player in the desktop app and the in-game menu. */
    prism.api.settings.Settings settings();

    /** Pieces of the HUD the player can move, resize and hide. Removed when the plugin is disabled. */
    prism.api.hud.Hud hud();

    /** Alerts the player routes to cards, chat, sound or party chat. */
    prism.api.alert.Alerts alerts();

    /** Web APIs that use the player's own keys (pasted on Prism's Sources and keys page). */
    prism.api.source.Sources sources();

    /** Hypixel's Mod API: where you are on Hypixel and your party. */
    prism.api.hypixel.Hypixel hypixel();

    /** Columns in the tab list, and how players are sorted there. */
    prism.api.tab.TabList tab();

    /** Lines above players' name tags. */
    prism.api.nametag.Nametags nametags();

    /** A window in the middle of the screen, for lookups and other things to read. */
    prism.api.screen.Screens screens();

    /** A folder for this plugin's own files (created on first call). */
    Path dataFolder();
}
