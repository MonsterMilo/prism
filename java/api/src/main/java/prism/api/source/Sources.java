package prism.api.source;

/**
 * Web APIs that need the player's own key (Hypixel, blacklists, nick databases). The player pastes
 * each key once on Prism's Sources and keys page, and can turn a source off there. Plugins aren't
 * handed the key: Prism adds it to requests for the source's own host. (Plugins run inside the game,
 * so this keeps keys out of plugin code and logs; it isn't a wall against a plugin that means harm.)
 *
 * <pre>{@code
 * Source urchin = ctx.sources().source("urchin", "Urchin", "Blacklist tags", "urchin.ws")
 *         .key("?key").test("/player/Technoblade");
 * urchin.get("/player/" + name).thenAccept(r -> { if (r.ok()) ... r.body() ... });
 * }</pre>
 *
 * Every plugin naming the same id shares one source and one key.
 */
public interface Sources {
    /**
     * Declares a source (or returns the one already declared under {@code id}, which must be on the
     * same site: {@code api.example.com} can share {@code example.com}'s source and key). Requests go
     * to {@code https://<host><path>}, with this call's host.
     *
     * @param id    letters, digits, {@code -} or {@code _}
     * @param label its name on the page, e.g. "Urchin"
     * @param what  what it's used for, one short line
     * @param host  e.g. {@code "api.example.com"}, with {@code :port} if needed; {@code "http://"} in
     *              front for an API without https (its key then travels unencrypted)
     */
    Source source(String id, String label, String what, String host);

    /**
     * Hypixel's API (api.hypixel.net), with the player's own key. Prism keeps to Hypixel's rate
     * limit for every plugin together: when it's nearly used up, requests answer "rate limited"
     * without asking Hypixel. Cache what you get; ask only for players in your game. Player lookups
     * ({@code /v2/player?uuid=}) are shared by every plugin for 10 minutes, so asking again is free.
     */
    Source hypixel();
}
