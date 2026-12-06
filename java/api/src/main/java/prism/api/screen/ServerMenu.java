package prism.api.screen;

import prism.api.game.Item;

/**
 * A menu the server opened that Prism kept off the screen ({@link prism.api.game.Controls#takeNextMenu}).
 * The server fills its slots just after opening it, so read {@link #changedAt()} or wait a moment
 * before looking for an item. Safe to read from any thread.
 */
public interface ServerMenu {
    /** The server's number for this menu. */
    int windowId();

    /** Its title, with {@code §} colour codes, e.g. "Play Bed Wars". */
    String title();

    /** How many slots the menu has (not counting your inventory). */
    int size();

    /** The item in a slot (0 is the top left), or null when it's empty. */
    Item item(int slot);

    /** When its items last changed ({@link System#currentTimeMillis()}), or 0 before any came. */
    long changedAt();

    /** Left-clicks a slot, as a click in the open menu would. False once it's closed. */
    boolean click(int slot);

    /** Tells the server it's closed. */
    void close();

    /** Whether the menu is closed (by {@link #close()}, the server, another menu or a new world). */
    boolean closed();
}
