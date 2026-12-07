package prism.api.source;

import java.util.concurrent.CompletableFuture;

/** One web API, declared with {@link Sources#source}. Safe to use from any thread. */
public interface Source {
    String id();

    String label();

    /**
     * Where the key goes: a request header (e.g. {@code "API-Key"}) or, starting with {@code ?},
     * a query parameter (e.g. {@code "?key"}), or {@code "{key}"} for a key inside the path: each
     * {@code {key}} in a request's path is replaced by it. A key pasted as a whole link on the source's
     * site stands for the part of it where {@code {key}} is: for {@code "/api/webhooks/{key}"}, a pasted
     * Discord webhook link gives its id and token. Without this the source needs no key. Returns this.
     */
    Source key(String where);

    /** A path whose answer 200 means the key works, for the page's Test button. Returns this. */
    Source test(String path);

    /**
     * This plugin's requests also work without a key: sent without one until the player pastes one.
     * Returns this.
     */
    default Source optionalKey() { return this; }

    /**
     * Keeps at least {@code ms} between requests to this source, from every plugin that uses it
     * together (for keys that allow one request every few seconds). A request that comes sooner waits
     * for its turn. Returns this.
     */
    default Source spacing(long ms) { return this; }

    /** Milliseconds until a request to this source would go without waiting (0: right away). */
    default long turnIn() { return 0; }

    /** False while the player has it turned off. */
    boolean enabled();

    /** Whether the player has pasted a key (always true for a source without one). */
    boolean hasKey();

    /**
     * Whether the source turned the pasted key down (401 or 403, e.g. an expired Hypixel key), until the
     * player pastes another one or its Test works.
     */
    default boolean keyRefused() { return false; }

    /** Whether a request can go now: turned on, and with a key unless {@link #optionalKey()} said it isn't needed. */
    default boolean usable() { return enabled() && hasKey(); }

    /**
     * GET {@code https://<host><path>}. Never fails: a turned-off source, a missing key, the rate
     * limit or a network error answers with {@link Reply#status()} 0 and the reason in
     * {@link Reply#error()}. Callbacks run on a Prism web thread (or yours, if it's already done):
     * use {@code scheduler().runOnClientThread} before touching the game.
     */
    CompletableFuture<Reply> get(String path);

    /** POST {@code body} as JSON. Same rules as {@link #get}. */
    CompletableFuture<Reply> post(String path, String body);
}
