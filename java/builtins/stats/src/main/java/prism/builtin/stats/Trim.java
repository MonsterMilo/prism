package prism.builtin.stats;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps only what Stats shows from a Hypixel player object (they're large: achievements, quests,
 * cosmetics), so thousands of players fit in memory for the whole session.
 */
final class Trim {
    /** Counted while trimming: quests completed, and ranks gifted. */
    static final String QUESTS = "prism.quests", GIFTED = "prism.gifted";
    private static final String[] TOP = {"uuid", "displayname", "rank", "prefix", "newPackageRank", "monthlyPackageRank",
        "packageRank", "rankPlusColor", "monthlyRankColor", "networkExp", "karma", "achievementPoints", "firstLogin", "lastLogin"};
    private static final String[] GAMES = {"Bedwars", "Duels", "SkyWars"};
    /** The few text stats kept (the rest of a game's stats are numbers). */
    private static final String[] TEXT = {"levelFormatted", "levelFormattedWithBrackets"};

    static Map<String, Object> player(Object raw) {
        if (!(raw instanceof Map)) return null;
        Map<?, ?> p = (Map<?, ?>) raw;
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : TOP) if (p.get(k) != null) out.put(k, p.get(k));
        long quests = 0;
        Object q = p.get("quests");
        if (q instanceof Map) for (Object quest : ((Map<?, ?>) q).values()) {
            Object done = quest instanceof Map ? ((Map<?, ?>) quest).get("completions") : null;
            if (done instanceof List) quests += ((List<?>) done).size();
        }
        out.put(QUESTS, quests);
        Object gifting = p.get("giftingMeta");
        Object given = gifting instanceof Map ? ((Map<?, ?>) gifting).get("ranksGiven") : null;
        out.put(GIFTED, given instanceof Number ? ((Number) given).longValue() : 0L);
        Map<String, Object> stats = new LinkedHashMap<>();
        Object all = p.get("stats");
        if (all instanceof Map) for (String g : GAMES) {
            Object game = ((Map<?, ?>) all).get(g);
            if (!(game instanceof Map)) continue;
            Map<String, Object> kept = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) game).entrySet()) {
                String k = String.valueOf(e.getKey());
                if (e.getValue() instanceof Number) kept.put(k, e.getValue());
                else for (String t : TEXT) if (t.equals(k)) kept.put(k, e.getValue());
            }
            stats.put(g, kept);
        }
        out.put("stats", stats);
        return out;
    }
}
