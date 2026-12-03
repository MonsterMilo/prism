package prism.api;

import java.util.UUID;
import java.util.function.Function;

/** Small changes to how the game draws things. Cancel a subscription to undo it. */
public interface Visuals {
    /** The hotbar's selection box slides to the new slot instead of jumping. */
    Subscription hotbarSlide();

    /**
     * Hitbox outlines (F3+B) in a colour per player: {@code color} gives 0xRRGGBB for a player's UUID,
     * or null to keep the game's white. The first one added is used.
     */
    Subscription hitboxColors(Function<UUID, Integer> color);
}
