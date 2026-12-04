package prism.api.chat;

import java.util.function.Function;
import java.util.function.Predicate;

import prism.api.Subscription;

/**
 * The game's chat box: which lines it shows, faces before them, and what's typed into it. Lines a
 * filter hides stay in the chat's history and come back when the filter changes (call
 * {@link #refresh()}). Call these on the client thread.
 */
public interface ChatBox {
    /**
     * Shows only the messages {@code visible} accepts (given each message's text without colour codes).
     * With several filters a message must pass them all. Cancel the subscription to remove it.
     */
    Subscription filter(Predicate<String> visible);

    /** Asks every filter again about every message in the chat's history (after a filter changed). */
    void refresh();

    /**
     * Draws a player's face before the messages {@code sender} names a player for (given each
     * message's text without colour codes; null for none). Faces need the player in the tab list.
     * The first one added is used.
     */
    Subscription heads(Function<String, String> sender);

    /**
     * Whether faces can be drawn on this client. Some clients draw the chat their own way (Lunar), and
     * then {@link #heads} does nothing.
     */
    default boolean headsAvailable() { return true; }

    /** True while the chat screen is open. */
    boolean open();

    /** What's typed in the open chat screen, or null when it's closed. */
    String input();

    /** Height of one chat line in GUI pixels, times the player's chat scale. */
    float lineHeight();
}
