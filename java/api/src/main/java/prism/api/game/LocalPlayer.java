package prism.api.game;

/** You: the player this game is playing as. */
public interface LocalPlayer extends Player {
    /**
     * Your name as the tab list and chat show it: your nick while you're nicked, else the same as
     * {@link #name()} (your account's name). Use this to find yourself in chat lines and the tab list.
     */
    default String shownName() { return name(); }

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

    /**
     * Your inventory by slot: 0-8 the hotbar (left to right), 9-35 the rest (top left to bottom right);
     * null where a slot is empty. Always 36 entries. Armour is in {@link #armor()}.
     */
    java.util.List<Item> inventory();

    /** The potion effects on you (Speed, Jump Boost...); empty when none. */
    default java.util.List<Effect> effects() { return java.util.Collections.emptyList(); }
}
