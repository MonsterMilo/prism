package prism.builtin.stats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

import prism.api.json.Json;
import prism.api.source.Source;

/**
 * Players' pings as Luna last saw them, asked only while a Ping column is shown. They come from
 * Prism's server (no key needed), which every Prism shares: it waits until tab stopped filling, then
 * asks for everyone in one request, so a game costs one. Kept until Prism stops; a player the server
 * couldn't answer for is asked again in a few minutes.
 */
final class Pings {
    /** Luna has no ping for the player (or the source is off). */
    static final int NONE = 0;
    private static final int BATCH = 100, KEEP = 5000;
    private static final long RETRY_MS = 5 * 60_000;
    /** No new player for this long: everyone's in tab. And the least time between two requests. */
    static final long SETTLE_MS = 3000, GAP_MS = 20_000;

    private final Source prism;
    private final Map<UUID, Integer> byPlayer = lru();
    private final Map<UUID, Long> failedAt = lru();
    /** Players not asked for yet, and when the last one was added (client thread). */
    private final Set<UUID> wanted = new LinkedHashSet<>();
    private long addedAt, askedAt;
    private volatile boolean asking;
    private volatile Set<UUID> inFlight = Collections.emptySet();
    private final LongSupplier clock;

    private static <V> Map<UUID, V> lru() {
        return Collections.synchronizedMap(new LinkedHashMap<UUID, V>(64, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<UUID, V> e) { return size() > KEEP; }
        });
    }

    Pings(Source prism) { this(prism, System::currentTimeMillis); }

    Pings(Source prism, LongSupplier clock) {
        this.prism = prism;
        this.clock = clock;
        askedAt = clock.getAsLong() - GAP_MS;
    }

    /** The player's ping in ms, {@link #NONE}, or null while not known yet (asked for by {@link #flush}). */
    Integer of(UUID id) {
        Integer p = byPlayer.get(id);
        if (p != null) return p;
        if (!prism.usable()) return NONE;
        Long failed = failedAt.get(id);
        if (failed != null && clock.getAsLong() - failed < RETRY_MS) return NONE;
        if (!inFlight.contains(id) && wanted.size() < KEEP && wanted.add(id)) addedAt = clock.getAsLong();
        return null;
    }

    /** Asks for the players {@link #of} was called for, once no more are coming (on the client thread). */
    void flush() {
        long time = clock.getAsLong();
        if (wanted.isEmpty() || asking || time - addedAt < SETTLE_MS || time - askedAt < GAP_MS) return;
        List<UUID> all = new ArrayList<>(wanted), batch = new ArrayList<>(all.subList(0, Math.min(BATCH, all.size())));
        wanted.removeAll(batch);
        inFlight = new HashSet<>(batch);
        askedAt = time;
        asking = true;
        StringBuilder body = new StringBuilder("{\"uuids\":[");
        for (int i = 0; i < batch.size(); i++) body.append(i == 0 ? "\"" : ",\"").append(plain(batch.get(i))).append('"');
        prism.post("/prism/pings", body.append("]}").toString()).whenComplete((r, t) -> {
            Object pings = null;
            try {
                if (t == null && r != null && r.ok()) pings = Json.at(Json.parse(r.body()), "pings");
            } catch (RuntimeException e) {
                // unreadable: everyone is asked again
            }
            long now = clock.getAsLong();
            for (UUID id : batch) {
                Map<?, ?> m = pings instanceof Map ? (Map<?, ?>) pings : Collections.emptyMap();
                if (!m.containsKey(plain(id))) {
                    failedAt.put(id, now);
                    continue;
                }
                Object ms = m.get(plain(id));
                byPlayer.put(id, ms instanceof Number ? Math.max(NONE, ((Number) ms).intValue()) : NONE);
                failedAt.remove(id);
            }
            inFlight = Collections.emptySet();
            asking = false;
        });
    }

    /** "87", greener for lower. */
    static String cell(Integer ms, boolean colours) {
        if (ms == null) return "§8…";
        if (ms <= NONE) return "§8-";
        return (!colours ? "§7" : ms < 80 ? "§a" : ms < 150 ? "§e" : ms < 250 ? "§6" : "§c") + ms;
    }

    private static String plain(UUID id) { return id.toString().replace("-", ""); }

    void clear() {
        byPlayer.clear();
        failedAt.clear();
    }
}
