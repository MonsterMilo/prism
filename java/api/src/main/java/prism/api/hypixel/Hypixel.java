package prism.api.hypixel;

import java.util.concurrent.CompletableFuture;

/**
 * Hypixel's Mod API: where you are and your party, straight from the server. Nothing is typed in
 * chat for it. Location changes also come as {@link prism.api.event.LocationEvent}.
 */
public interface Hypixel {
    /** True while connected to Hypixel. */
    boolean connected();

    /**
     * Where you are, or null before Hypixel has said (it says on every server change, so after
     * Prism loads mid-game it's known from the next lobby or game).
     */
    Location location();

    /**
     * Asks Hypixel for your party. Fails when you're not on Hypixel or it doesn't answer within 5
     * seconds. It may complete on any thread, even right away: hop to the client thread
     * ({@link prism.api.Scheduler#runOnClientThread}) before touching the game.
     */
    CompletableFuture<Party> party();
}
