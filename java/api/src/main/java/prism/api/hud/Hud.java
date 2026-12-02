package prism.api.hud;

/**
 * Pieces of the HUD. The player moves, resizes and hides them in the HUD editor, and Prism remembers
 * where each one goes. Pieces added here are removed when the plugin is disabled.
 *
 * <pre>{@code
 * ctx.hud().add("clock", "Clock", Anchor.TOP_RIGHT, 4, 4, new HudPiece() {
 *     public float width(Canvas c, boolean example) { return c.textWidth("00:00", 8, true); }
 *     public float height(Canvas c, boolean example) { return c.lineHeight(8); }
 *     public void draw(Canvas c, boolean example) {
 *         c.text(LocalTime.now().toString().substring(0, 5), 0, 0, 8, c.palette().text(), true);
 *     }
 * });
 * }</pre>
 */
public interface Hud {
    /**
     * Adds a piece. {@code id} is unique within the plugin; {@code label} is what the editor calls it.
     * {@code anchor}, {@code x} and {@code y} are where it starts: the piece's matching corner or
     * edge sits {@code x} GUI units in from the left or right edge and {@code y} in from the top or
     * bottom. Adding an id again replaces that piece.
     */
    HudElement add(String id, String label, Anchor anchor, float x, float y, HudPiece piece);

    /** Opens the HUD editor (on the client thread, once no other screen is in the way). */
    void openEditor();
}
