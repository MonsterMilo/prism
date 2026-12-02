package prism.api.screen;

/**
 * A window in the middle of the screen, in the menu's theme: a title, a close button and your
 * content, which scrolls when it's taller than the screen. Esc closes it.
 *
 * <pre>{@code
 * ctx.screens().open(new Panel() {
 *     public String title() { return "Technoblade"; }
 *     public float draw(Canvas c, float width, float mouseX, float mouseY) {
 *         c.text("§6[3020✪] §fTechnoblade", 0, 0, 9, c.palette().text(), true);
 *         return 12;   // the height used
 *     }
 * });
 * }</pre>
 */
public interface Screens {
    /** Opens the panel (from any thread; it shows on the next frame), replacing your open one. */
    void open(Panel panel);

    /** Closes your panel if it's open. */
    void close();
}
