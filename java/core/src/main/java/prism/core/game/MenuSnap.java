package prism.core.game;

import prism.api.game.Item;

/** An open chest-like menu: its items, and where each slot is drawn (inside the menu). */
public final class MenuSnap implements prism.api.screen.Container {
    String title;
    Item[] items;
    int[] xs, ys;

    @Override public String title() { return title; }
    @Override public int size() { return items.length; }
    @Override public Item item(int slot) { return slot >= 0 && slot < items.length ? items[slot] : null; }
    public int x(int slot) { return xs[slot]; }
    public int y(int slot) { return ys[slot]; }
}
