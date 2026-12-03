package prism.api.event;

import prism.api.screen.Container;

/**
 * You clicked a slot of a chest-like menu (on the client thread), before the game handles it.
 * Cancel it to ignore the click, or {@link #middleClick()} to send it as a middle click (servers'
 * menus treat that as a normal pick, and the item never lands on your cursor).
 */
public final class ContainerClickEvent extends Cancellable {
    private final Container container;
    private final int slot;
    private int button, mode;

    public ContainerClickEvent(Container container, int slot, int button, int mode) {
        this.container = container;
        this.slot = slot;
        this.button = button;
        this.mode = mode;
    }

    public Container container() { return container; }

    /** The slot clicked: below {@code container().size()} a menu slot, above it your inventory; -999 outside. */
    public int slot() { return slot; }

    /** 0 left, 1 right, 2 middle. */
    public int button() { return button; }

    /** The game's click type: 0 a normal click, 1 shift-click, 2 a hotbar key, 3 middle click... */
    public int mode() { return mode; }

    /** Sends it as a middle click instead. */
    public void middleClick() {
        button = 2;
        mode = 3;
    }
}
