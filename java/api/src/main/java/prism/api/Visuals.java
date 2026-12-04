package prism.api;

import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Small changes to how the game draws things. Cancel a subscription to undo it. */
public interface Visuals {
    /** The hotbar's selection box slides to the new slot instead of jumping. */
    Subscription hotbarSlide();

    /**
     * Hitbox outlines (F3+B) in a colour per player: {@code color} gives 0xRRGGBB for a player's UUID,
     * or null to keep the game's white. Arrows take their shooter's colour. The first one added is used.
     */
    Subscription hitboxColors(Function<UUID, Integer> color);

    /**
     * A line in the action bar (just above the hotbar) for as long as {@code text} gives one
     * ({@code §} colours; null shows nothing). Asked a couple of times a second on the client thread.
     * It stays over the server's own action bar messages, which show only while no plugin has a line.
     * The first one added that has a line shows.
     */
    Subscription actionBar(Supplier<String> text);
}
