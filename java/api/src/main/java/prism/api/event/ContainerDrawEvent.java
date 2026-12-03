package prism.api.event;

import prism.api.screen.Container;

/**
 * A chest-like menu is being drawn, its items already on screen (on the client thread). Tint slots
 * to mark them; tints are drawn over the items and under the tooltip.
 */
public final class ContainerDrawEvent {
    private final Container container;
    private final int[] tints;

    public ContainerDrawEvent(Container container) {
        this.container = container;
        this.tints = new int[container.size()];
    }

    public Container container() { return container; }

    /** Covers a menu slot with a colour (0xAARRGGBB; keep it see-through). The last tint wins. */
    public void tint(int slot, int color) {
        if (slot >= 0 && slot < tints.length) tints[slot] = color;
    }

    /** The tint for a slot, 0 for none. */
    public int tintOf(int slot) { return slot >= 0 && slot < tints.length ? tints[slot] : 0; }
}
