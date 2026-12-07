package prism.api.game;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import prism.api.screen.ServerMenu;

/**
 * Doing things as the player: turning the camera, picking a hotbar slot, using the held item,
 * clicking an entity, and server menus that stay off the screen. For helpers the player starts
 * themselves (a command, a key), never for playing in their place.
 *
 * <p>Get it from {@link prism.api.Game#controls()}. Call it on the client thread (event handlers and
 * scheduler tasks run there). What a plugin started here is stopped when the plugin stops.
 *
 * <pre>{@code
 * Controls c = game.controls();
 * c.turn(yaw, pitch, 60).thenAccept(done -> { if (done) c.interact(npc); });
 * }</pre>
 */
public interface Controls {
    /**
     * Turns the camera to {@code yaw}/{@code pitch} (degrees, as {@link Entity#yaw()} and
     * {@link Entity#pitch()}) over {@code ms}, easing in and out like a quick mouse move, by the
     * shortest way round. Starting a turn ends the one before.
     *
     * @return completes on the client thread once the camera is there and the game has told the
     *     server where you look (so a click after it goes that way): {@code true}, or {@code false}
     *     when it was stopped first ({@link #stopTurn()}, a new world, the plugin stopping). Moving the
     *     mouse during a turn adds to it: compare {@link LocalPlayer#yaw()} afterwards when it matters.
     */
    CompletableFuture<Boolean> turn(float yaw, float pitch, int ms);

    /** Stops this plugin's turn where it is (its future completes {@code false}); another plugin's carries on. */
    void stopTurn();

    /** Holds hotbar slot {@code slot} (0 to 8), as the number keys do. */
    boolean selectSlot(int slot);

    /** Uses the held item, as a right-click at the air does. False when there's no world or nothing is held. */
    boolean useItem();

    /** Right-clicks an entity (from {@link World#entities()}). False when it's gone or out of this world. */
    boolean interact(Entity entity);

    /** Left-clicks an entity, with the arm swing. False when it's gone or out of this world. */
    boolean attack(Entity entity);

    /**
     * The next menu the server opens within {@code ms} doesn't show on the screen: it comes to
     * {@code opened} (on the client thread) as a {@link ServerMenu} to read and click. Asking again
     * replaces the last ask. When none opens in time, nothing is called. {@code ms} 0 drops this
     * plugin's ask (another plugin's stays).
     */
    void takeNextMenu(int ms, Consumer<ServerMenu> opened);
}
