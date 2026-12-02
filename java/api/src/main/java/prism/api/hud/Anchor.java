package prism.api.hud;

/** A point of the screen a HUD piece is placed from. The piece keeps its distance to it when the window resizes. */
public enum Anchor {
    TOP_LEFT, TOP, TOP_RIGHT,
    LEFT, CENTER, RIGHT,
    BOTTOM_LEFT, BOTTOM, BOTTOM_RIGHT;

    /** 0 for the left edge, 0.5 for the middle, 1 for the right edge. */
    public float fx() { return ordinal() % 3 * 0.5f; }

    /** 0 for the top edge, 0.5 for the middle, 1 for the bottom edge. */
    public float fy() { return ordinal() / 3 * 0.5f; }
}
