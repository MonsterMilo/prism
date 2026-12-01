package prism.api;

/** The running Minecraft client. */
public interface Game {
    /**
     * Which class names this client uses: {@code "mcp"} (Lunar), {@code "srg"} (Forge)
     * or {@code "notch"} (vanilla and vanilla-based clients).
     */
    String mappings();

    /** The game's class loader, for plugins that work with Minecraft classes directly. */
    ClassLoader classLoader();

    /**
     * Shows a message in the player's own chat (only they see it, nothing is sent to the server).
     * Supports {@code §} colour codes. Safe to call from any thread.
     */
    void chat(String message);

    /**
     * Sends a chat message or a command (starting with {@code /}) to the server, as if the player
     * typed it. Prism commands don't run and {@link prism.api.event.ChatSendEvent} isn't raised.
     * Does nothing outside a world. Safe to call from any thread.
     */
    void sendChat(String message);

    /** 2D drawing for RenderOverlayEvent handlers. */
    Draw draw();

    // ------------------------------------------------------------------ game data
    // Snapshots taken when called. Call these on the client thread (event handlers and scheduler
    // tasks run there); they throw IllegalStateException on other threads.

    /** You, or null outside a world. */
    prism.api.game.LocalPlayer player();

    /** The world you're in, or null outside one. */
    prism.api.game.World world();

    /** The tab list in the order it's shown; empty outside a server. */
    java.util.List<prism.api.game.TabEntry> tabList();

    /** The scoreboard on the right of the screen, or null if there's none. */
    prism.api.game.Sidebar sidebar();
}
