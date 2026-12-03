package prism.api.screen;

import prism.api.game.Item;

/** A chest-like menu that's open (a server's shop or menu), as it was when read. */
public interface Container {
    /** Its title, with {@code §} colour codes, e.g. "Item Shop". */
    String title();

    /** How many slots the menu has (not counting your inventory below it). */
    int size();

    /** The item in a menu slot (0 is the top left), or null when it's empty. */
    Item item(int slot);
}
