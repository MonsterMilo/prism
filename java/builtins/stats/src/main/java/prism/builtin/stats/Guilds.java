package prism.builtin.stats;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import prism.api.json.Json;
import prism.api.source.Source;

/**
 * Players' guilds, asked only while a Guild column is shown: one request per player, and a guild's
 * member list answers for every member at once. Kept until Prism stops (failures asked again later).
 */
final class Guilds {
    /** A guild as a column shows it; {@link #NONE} for a player in no guild. */
    static final class Guild {
        final String name, tag;
        final char colour;
        final int level;

        Guild(String name, String tag, char colour, int level) {
            this.name = name;
            this.tag = tag;
            this.colour = colour;
            this.level = level;
        }
    }

    static final Guild NONE = new Guild("", "", '8', 0);
    private static final Guild PENDING = new Guild("", "", '8', 0), FAILED = new Guild("", "", '8', 0);
    private static final int AT_ONCE = 2, KEEP = 5000;
    private static final long RETRY_MS = 2 * 60_000;

    private final Source hypixel;
    /** Each player's guild, the least recently used going past {@code KEEP} (a reply names every member). */
    private final Map<UUID, Guild> byPlayer = lru();
    private final Map<UUID, Long> failedAt = lru();

    private static <V> Map<UUID, V> lru() {
        return java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<UUID, V>(64, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<UUID, V> e) { return size() > KEEP; }
        });
    }
    private final AtomicInteger asking = new AtomicInteger();

    Guilds(Source hypixel) { this.hypixel = hypixel; }

    /** The player's guild, {@link #NONE}, or null while not known yet (asking if it can). */
    Guild of(UUID id) {
        Guild g = byPlayer.get(id);
        if (g == PENDING) return null;
        if (g == FAILED) {
            Long at = failedAt.get(id);
            if (at != null && System.currentTimeMillis() - at < RETRY_MS) return NONE;
            g = null;
        }
        if (g != null) return g;
        ask(id);
        return null;
    }

    private void ask(UUID id) {
        if (asking.get() >= AT_ONCE) return;
        asking.incrementAndGet();
        byPlayer.put(id, PENDING);
        hypixel.get("/v2/guild?player=" + id.toString().replace("-", "")).whenComplete((r, t) -> {
            asking.decrementAndGet();
            try {
                if (t != null || r == null || !r.ok()) throw new IllegalStateException();
                Object g = Json.at(Json.parse(r.body()), "guild");
                if (!(g instanceof Map)) {
                    byPlayer.put(id, NONE);
                    return;
                }
                String tag = Json.str(g, "tag");
                Guild guild = new Guild(String.valueOf(Json.str(g, "name")), tag == null ? "" : tag,
                        Ranks.code(Json.str(g, "tagColor"), '7'), Lookup.guildLevel(Json.num(g, "exp", 0).doubleValue()));
                Object members = Json.at(g, "members");
                if (members instanceof List) for (Object m : (List<?>) members) {
                    UUID u = uuid(Json.str(m, "uuid"));
                    if (u != null) byPlayer.put(u, guild);
                }
                byPlayer.put(id, guild);   // last, so the members can't push it out
                failedAt.remove(id);
            } catch (RuntimeException e) {
                byPlayer.put(id, FAILED);
                failedAt.put(id, System.currentTimeMillis());
            }
        });
    }

    static UUID uuid(String s) {
        if (s == null || s.length() != 32) return null;
        try {
            return new UUID(Long.parseUnsignedLong(s.substring(0, 16), 16), Long.parseUnsignedLong(s.substring(16), 16));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    void clear() {
        byPlayer.clear();
        failedAt.clear();
    }
}
