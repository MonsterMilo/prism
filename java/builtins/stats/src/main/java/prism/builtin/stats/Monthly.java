package prism.builtin.stats;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import prism.api.json.Json;
import prism.api.source.Reply;
import prism.api.source.Source;

/**
 * Players' Bed Wars stats over the last 30 days or this month, asked only while a monthly column is shown. Hypixel
 * keeps no such numbers, so they come from the player's Aurora key (10 players per request) or else
 * their Urchin key (one request per player, kept well under Urchin's limit). Each player is asked
 * once per session; failures are asked again after a while.
 */
final class Monthly {
    /** No key for either source. */
    static final Map<String, Object> NO_KEY = Collections.unmodifiableMap(new LinkedHashMap<>());
    /** The last ask failed (shown as "?", not as "played nothing"); asked again in a while. */
    static final Map<String, Object> UNKNOWN = Collections.unmodifiableMap(new LinkedHashMap<>());
    private static final Map<String, Object> PENDING = new LinkedHashMap<>(), FAILED = new LinkedHashMap<>();
    private static final int BATCH = 10, URCHIN_AT_ONCE = 2, URCHIN_BUDGET = 100, KEEP = 5000;
    private static final long RETRY_MS = 2 * 60_000, WINDOW_MS = 5 * 60_000;

    private final Source aurora, urchin;
    private final Map<UUID, Map<String, Object>> byPlayer = Collections.synchronizedMap(
            new LinkedHashMap<UUID, Map<String, Object>>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<UUID, Map<String, Object>> e) { return size() > KEEP; }
            });
    private final Map<UUID, Long> failedAt = new java.util.concurrent.ConcurrentHashMap<>();
    /** Bumped by {@link #clear}: answers to an older ask (another period or source) are dropped. */
    private final AtomicInteger generation = new AtomicInteger();
    /** Players wanted this refresh and not asked yet. */
    private final List<UUID> wanted = new ArrayList<>();
    private final AtomicInteger asking = new AtomicInteger();
    private final Deque<Long> urchinAsked = new ArrayDeque<>();
    private volatile Source using;
    private final java.util.function.BooleanSupplier thisMonth;
    private volatile boolean usingMonth;

    /** {@code thisMonth}: from the 1st of the month (your time) instead of the last 30 days. */
    Monthly(Source aurora, Source urchin, java.util.function.BooleanSupplier thisMonth) {
        this.aurora = aurora;
        this.urchin = urchin;
        this.thisMonth = thisMonth;
    }

    /** Where the period starts (ms). */
    long from(long now) {
        if (!thisMonth.getAsBoolean()) return now - 30L * 24 * 60 * 60_000;
        return java.time.LocalDate.now().withDayOfMonth(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** The period in whole days, for Urchin (1 to 30). */
    int days(long now) {
        long d = (now - from(now) + 24L * 60 * 60_000 - 1) / (24L * 60 * 60_000);
        return (int) Math.max(1, Math.min(30, d));
    }

    boolean hasKey() { return usable(aurora) || usable(urchin); }

    private static boolean usable(Source s) { return s.enabled() && s.hasKey(); }

    /**
     * The player's Bed Wars changes ("final_kills_bedwars" and so on), {@link #NO_KEY}, or null while
     * not known yet (it's then asked for at the next {@link #flush}).
     */
    Map<String, Object> of(UUID id) {
        if (!hasKey()) return NO_KEY;
        Source now = usable(aurora) ? aurora : urchin;
        boolean month = thisMonth.getAsBoolean();
        if (now != using || month != usingMonth) {   // a key added or removed, or the period changed: ask afresh
            using = now;
            usingMonth = month;
            clear();
        }
        Map<String, Object> m = byPlayer.get(id);
        if (m == PENDING) return null;
        if (m == FAILED) {
            Long at = failedAt.get(id);
            if (at != null && System.currentTimeMillis() - at < RETRY_MS) return UNKNOWN;
            m = null;
        }
        if (m != null) return m;
        if (!wanted.contains(id)) wanted.add(id);
        return null;
    }

    /** Asks for the players {@link #of} was called for (on the client thread, after each refresh). */
    void flush() {
        if (wanted.isEmpty()) return;
        List<UUID> ids = new ArrayList<>(wanted);
        wanted.clear();
        if (usable(aurora)) {
            if (asking.get() > 0) return;   // one batch at a time
            List<UUID> batch = ids.subList(0, Math.min(BATCH, ids.size()));
            askAurora(new ArrayList<>(batch));
        } else if (usable(urchin)) {
            for (UUID id : ids) {
                if (asking.get() >= URCHIN_AT_ONCE || !urchinBudget()) return;
                askUrchin(id);
            }
        }
    }

    private boolean urchinBudget() {
        long now = System.currentTimeMillis();
        while (!urchinAsked.isEmpty() && now - urchinAsked.peekFirst() > WINDOW_MS) urchinAsked.pollFirst();
        if (urchinAsked.size() >= URCHIN_BUDGET) return false;
        urchinAsked.addLast(now);
        return true;
    }

    private void askAurora(List<UUID> ids) {
        StringBuilder body = new StringBuilder("{\"uuids\":[");
        for (int i = 0; i < ids.size(); i++) body.append(i == 0 ? "\"" : ",\"").append(plain(ids.get(i))).append('"');
        body.append("],\"from\":").append(from(System.currentTimeMillis())).append('}');
        for (UUID id : ids) byPlayer.put(id, PENDING);
        asking.incrementAndGet();
        int gen = generation.get();
        aurora.post("/v4/sessions/custom", body.toString()).whenComplete((r, t) -> {
            asking.decrementAndGet();
            if (gen != generation.get()) return;
            Map<UUID, Map<String, Object>> got = new LinkedHashMap<>();
            boolean ok = t == null && r != null && (r.ok() || r.status() == 404);
            if (ok && r.ok()) {
                try {
                    Object sessions = Json.at(Json.parse(r.body()), "sessions");
                    Iterable<?> records = sessions instanceof List ? (List<?>) sessions
                            : sessions instanceof Map ? ((Map<?, ?>) sessions).values() : Collections.emptyList();
                    for (Object rec : records) {
                        UUID u = Guilds.uuid(Json.str(rec, "uuid") == null ? null : Json.str(rec, "uuid").replace("-", ""));
                        if (u != null) got.put(u, bedwars(Json.at(rec, "delta") != null ? Json.at(rec, "delta") : rec));
                    }
                } catch (RuntimeException e) {
                    ok = false;
                }
            }
            for (UUID id : ids) {
                if (!ok) fail(id);
                else byPlayer.put(id, got.containsKey(id) ? got.get(id) : new LinkedHashMap<>());   // no record: nothing played
            }
        });
    }

    private void askUrchin(UUID id) {
        byPlayer.put(id, PENDING);
        asking.incrementAndGet();
        int gen = generation.get();
        urchin.get("/v3/player/sessions/custom?duration=" + days(System.currentTimeMillis()) + "d&player=" + plain(id)).whenComplete((r, t) -> {
            asking.decrementAndGet();
            if (gen != generation.get()) return;
            try {
                if (t != null || r == null) throw new IllegalStateException();
                if (r.status() == 404) {
                    byPlayer.put(id, new LinkedHashMap<>());
                    return;
                }
                if (!r.ok()) throw new IllegalStateException();
                byPlayer.put(id, bedwars(Json.at(Json.parse(r.body()), "delta")));
            } catch (RuntimeException e) {
                fail(id);
            }
        });
    }

    private void fail(UUID id) {
        byPlayer.put(id, FAILED);
        failedAt.put(id, System.currentTimeMillis());
    }

    /**
     * The Bed Wars part of a session's changes as plain numbers. A change is a bare number, or
     * {old, new} for a stat that appeared (old null counts as 0).
     */
    static Map<String, Object> bedwars(Object delta) {
        Object bw = delta;
        Object stats = Json.at(delta, "stats");
        if (stats instanceof Map) bw = ((Map<?, ?>) stats).get("Bedwars");
        else if (Json.at(delta, "Bedwars") instanceof Map) bw = Json.at(delta, "Bedwars");
        Map<String, Object> out = new LinkedHashMap<>();
        if (!(bw instanceof Map) || ((Map<?, ?>) bw).containsKey("new")) return out;   // no baseline at all
        for (Map.Entry<?, ?> e : ((Map<?, ?>) bw).entrySet()) {
            Object v = e.getValue();
            if (v instanceof Number) out.put(String.valueOf(e.getKey()), ((Number) v).longValue());
            else if (v instanceof Map && ((Map<?, ?>) v).get("new") instanceof Number) {
                Object old = ((Map<?, ?>) v).get("old");
                long was = old instanceof Number ? ((Number) old).longValue() : 0;
                out.put(String.valueOf(e.getKey()), ((Number) ((Map<?, ?>) v).get("new")).longValue() - was);
            }
        }
        return out;
    }

    /** Stats for the mode ({@code prefix}), or null when they played none in the period. */
    static Bedwars stats(Map<String, Object> changes, String prefix) {
        if (changes == null || changes == NO_KEY) return null;
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("Bedwars", changes);
        Map<String, Object> player = new LinkedHashMap<>();
        player.put("stats", stats);
        Bedwars b = Bedwars.from(player, prefix);
        return b.wins + b.losses + b.finals + b.finalDeaths + b.games == 0 ? null : b;
    }

    private static String plain(UUID id) { return id.toString().replace("-", ""); }

    void clear() {
        generation.incrementAndGet();
        byPlayer.clear();
        failedAt.clear();
        wanted.clear();
    }
}
