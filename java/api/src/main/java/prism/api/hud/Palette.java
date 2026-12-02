package prism.api.hud;

/**
 * The colours of the player's Prism theme (set in the menu), so plugins' pieces match Prism's own.
 * All ARGB.
 */
public interface Palette {
    /** The theme's name ("Frost", "Midnight"...). */
    String name();

    /** True for light themes (dark text on light cards). */
    boolean light();

    /** Background of a card or panel. Partly see-through. */
    int card();

    /** A card's outline (0 when the theme has none). */
    int border();

    /** Main text. */
    int text();

    /** Secondary text. */
    int muted();

    /** Least important text. */
    int faint();

    /** The accent colour. */
    int accent();

    /** Text drawn on the accent colour. */
    int accentText();

    /** Soft shadow under cards (0 when the theme has none). */
    int shadow();

    int good();

    int bad();
}
