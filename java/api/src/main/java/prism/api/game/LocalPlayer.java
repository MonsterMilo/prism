package prism.api.game;

/** You: the player this game is playing as. */
public interface LocalPlayer extends Player {
    float maxHealth();

    /** Extra (golden) hearts, in half hearts. */
    float absorption();

    /** Hunger, 0-20. */
    int food();

    float saturation();

    int xpLevel();

    /** The selected hotbar slot, 0-8. */
    int hotbarSlot();

    GameMode gameMode();
}
