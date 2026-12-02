package prism.api.hud;

/** A piece added with {@link Hud#add}. */
public interface HudElement {
    String id();

    String label();

    /** False when the player hid it in the HUD editor. */
    boolean shown();

    /** Its scale, set in the HUD editor (1 = as drawn). */
    float scale();

    /** Takes the piece off the HUD (its saved place is kept). */
    void remove();
}
