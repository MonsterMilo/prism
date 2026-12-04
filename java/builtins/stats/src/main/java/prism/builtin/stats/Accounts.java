package prism.builtin.stats;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import prism.api.PluginContext;
import prism.api.game.TabEntry;
import prism.api.json.Json;
import prism.api.source.Source;

/** Players' names to their accounts: the tab list when they're in it, else Mojang's API (kept). */
final class Accounts {
    private static final UUID NOBODY = new UUID(0, 0);
    private final PluginContext ctx;
    private final Map<String, UUID> known = new ConcurrentHashMap<>();
    private Source mojang;

    /** When each name not yet known was last asked for (a failed one is asked again after a minute). */
    private final Map<String, Long> asked = new ConcurrentHashMap<>();

    Accounts(PluginContext ctx) { this.ctx = ctx; }

    /** The account with this name if it's known, else null (and Mojang is asked, once a minute at most). Call on the client thread. */
    UUID peek(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        UUID k = known.get(key);
        if (k != null) return k == NOBODY ? null : k;
        long now = System.currentTimeMillis();
        Long at = asked.get(key);
        if (at != null && now - at < 60_000) return null;
        asked.put(key, now);
        CompletableFuture<UUID> f = find(name);
        if (f.isDone() && !f.isCompletedExceptionally()) {
            asked.remove(key);
            return f.join();
        }
        f.thenRun(() -> asked.remove(key));   // known now; a failure waits its minute
        return null;
    }

    /** The account with this name, or null when there's none (a nick, most likely). Call on the client thread. */
    CompletableFuture<UUID> find(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        for (TabEntry e : ctx.game().tabList()) {
            UUID id = e.uuid();
            if (id != null && id.version() == 4 && e.name().equalsIgnoreCase(name)) return CompletableFuture.completedFuture(id);
        }
        UUID k = known.get(key);
        if (k != null) return CompletableFuture.completedFuture(k == NOBODY ? null : k);
        if (!name.matches("[A-Za-z0-9_]{1,16}")) return CompletableFuture.completedFuture(null);   // can't be a name
        if (mojang == null) mojang = ctx.sources().source("mojang", "Mojang", "Players' names to accounts", "api.mojang.com");
        return mojang.get("/users/profiles/minecraft/" + name).thenApply(r -> {
            if (r.status() == 204 || r.status() == 404) {
                known.put(key, NOBODY);
                return null;
            }
            if (!r.ok()) throw new IllegalStateException(r.status() == 0 ? r.error() : "Mojang answered " + r.status());
            String id = Json.str(Json.parse(r.body()), "id");
            if (id == null || id.length() != 32) throw new IllegalStateException("no id from Mojang");
            UUID u = new UUID(Long.parseUnsignedLong(id.substring(0, 16), 16), Long.parseUnsignedLong(id.substring(16), 16));
            known.put(key, u);
            return u;
        });
    }
}
