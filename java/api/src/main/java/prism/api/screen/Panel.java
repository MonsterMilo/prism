package prism.api.screen;

import prism.api.hud.Canvas;

/** What a {@link Screens} window shows. Called on the client thread, every frame while it's open. */
public interface Panel {
    /** The window's title. */
    String title();

    /** The content's width in GUI units (the window shrinks to fit small screens). */
    default float width() { return 300; }

    /**
     * Draws the content from its top left, and returns its height. The mouse is in the same
     * units, or NaN when it's outside the content.
     */
    float draw(Canvas c, float width, float mouseX, float mouseY);

    /** A click in the content, in the units {@link #draw} uses (0 left button, 1 right). */
    default void click(float x, float y, int button) {}

    /** A key typed while open (Esc closes the window instead). */
    default void key(char c, int key) {}

    /** The window closed. */
    default void closed() {}
}
