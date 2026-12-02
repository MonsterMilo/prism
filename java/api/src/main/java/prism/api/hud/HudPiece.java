package prism.api.hud;

/**
 * Something drawn on the HUD. Prism asks for its size, places and scales it, then calls
 * {@link #draw} with (0, 0) at the piece's top left. All three run on the client thread, every frame.
 *
 * <p>{@code example} is true in the HUD editor: when there's nothing real to show (no game, no
 * timer running), return a size and draw sample content so the player can see and place the piece.
 */
public interface HudPiece {
    /** Width in GUI units; 0 or less hides the piece this frame. {@code canvas} is for measuring text. */
    float width(Canvas canvas, boolean example);

    /** Height in GUI units; 0 or less hides the piece this frame. {@code canvas} is for measuring text. */
    float height(Canvas canvas, boolean example);

    void draw(Canvas canvas, boolean example);
}
