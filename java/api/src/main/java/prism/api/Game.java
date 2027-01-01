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

    // ------------------------------------------------------------------ the game's own names
    // Lunar uses MCP names, Forge MCP class names with SRG member names, and vanilla obfuscated
    // names. Give every name (from your mappings tool) and Prism picks the one this client uses.

    /**
     * A Minecraft class, e.g. {@code gameClass("net.minecraft.network.play.client.C01PacketChatMessage", "ie")}.
     * {@code vanilla} may be null for a class Prism knows itself.
     *
     * @throws ClassNotFoundException when this client has no such class
     */
    Class<?> gameClass(String mcp, String vanilla) throws ClassNotFoundException;

    /** The name of a field or method on this client, e.g. {@code member("thePlayer", "field_71439_g", "h")}. */
    String member(String mcp, String srg, String vanilla);

    /** A field of a Minecraft class (made accessible), found by {@link #member}. */
    java.lang.reflect.Field field(Class<?> owner, String mcp, String srg, String vanilla) throws NoSuchFieldException;

    /** A method of a Minecraft class (made accessible), found by {@link #member} and its parameter types. */
    java.lang.reflect.Method method(Class<?> owner, String mcp, String srg, String vanilla, Class<?>... params)
            throws NoSuchMethodException;

    /**
     * Shows a message in the player's own chat (only they see it, nothing is sent to the server).
     * Supports {@code §} colour codes. Safe to call from any thread.
     */
    void chat(String message);

    /**
     * {@link #chat(String)} with {@code hover} shown when the mouse is over the line (null: none).
     * Both support {@code §} colour codes and {@code \n} in the hover. Safe to call from any thread.
     */
    void chat(String message, String hover);

    /**
     * {@link #chat(String, String)} followed by buttons, each a space apart: their text, their own
     * hover and the command a click runs (see {@link prism.api.chat.Button}). A client without chat
     * buttons shows their text. Safe to call from any thread.
     */
    default void chat(String message, String hover, prism.api.chat.Button... buttons) {
        StringBuilder line = new StringBuilder(message);
        if (buttons != null) for (prism.api.chat.Button b : buttons) if (b != null) line.append(' ').append(b.text());
        chat(line.toString(), hover);
    }

    /**
     * Shows a line in Prism's chat style: {@link prism.api.chat.Style#TAG}, then {@code message} in grey
     * (colour codes in it still work). Safe to call from any thread.
     */
    default void say(String message) { chat(prism.api.chat.Style.TAG + prism.api.chat.Style.TEXT + message); }

    /** {@link #say(String)} with {@code hover} shown when the mouse is over the line (null: none). */
    default void say(String message, String hover) {
        chat(prism.api.chat.Style.TAG + prism.api.chat.Style.TEXT + message, hover);
    }

    /** {@link #say(String, String)} followed by buttons, as {@link #chat(String, String, prism.api.chat.Button...)}. */
    default void say(String message, String hover, prism.api.chat.Button... buttons) {
        chat(prism.api.chat.Style.TAG + prism.api.chat.Style.TEXT + message, hover, buttons);
    }

    /**
     * A player's name in the colour the game shows it in: their team colour in a game, else their
     * colour in the tab list, else white. E.g. {@code "§cBob"}. Safe to call from any thread (off
     * the client thread it uses what was seen up to a second ago).
     */
    default String name(String player) { return prism.api.chat.Style.VALUE + player; }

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

    /**
     * One player's tab list entry by their exact name, or null when the server doesn't list them.
     * Finds players past the 80 that {@link #tabList()} gives, on servers that list everyone online.
     */
    default prism.api.game.TabEntry tabEntry(String name) {
        for (prism.api.game.TabEntry e : tabList()) if (e.name() != null && e.name().equals(name)) return e;
        return null;
    }

    /** The scoreboard on the right of the screen, or null if there's none. */
    prism.api.game.Sidebar sidebar();

    /**
     * The numbers the server shows under players' names (often their health), by name as the server
     * sent it; empty when it shows none. Includes players too far away to see.
     */
    default java.util.Map<String, Integer> belowNames() { return java.util.Collections.emptyMap(); }

    /** The chest-like menu that's open (a server's shop or menu), or null when there's none. */
    default prism.api.screen.Container container() { return null; }

    /**
     * Doing things as the player (turning, the hotbar, using, clicking, menus kept off the screen),
     * or null on a client where Prism can't. See {@link prism.api.game.Controls}.
     */
    default prism.api.game.Controls controls() { return null; }

    /** The chat box: filters, faces and what's typed. */
    default prism.api.chat.ChatBox chatBox() { return null; }

    /** Small changes to how the game draws things (hotbar, hitboxes). */
    default Visuals visuals() { return null; }
}
