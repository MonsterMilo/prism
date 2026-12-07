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

    /** Stat names, shared by every player (the same few thousand names repeat for everyone). */
    private static final Map<String, String> NAMES = new java.util.concurrent.ConcurrentHashMap<>();

    private static String name(String k) {
        String had = NAMES.putIfAbsent(k, k);
        return had != null ? had : k;
    }

    /**
     * One game's stats, compact: shared names and plain numbers instead of a map entry, a String and a
     * boxed number for each stat (a long-time player has over a thousand). Read-only.
     */
    static final class Stats extends java.util.AbstractMap<String, Object> {
        private final String[] names;
        private final double[] values;
        private final Map<String, Object> text = new java.util.HashMap<>(2);

        Stats(Map<?, ?> game) {
            java.util.TreeMap<String, Number> nums = new java.util.TreeMap<>();
            for (Map.Entry<?, ?> e : game.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (e.getValue() instanceof Number) nums.put(k, (Number) e.getValue());
                else for (String t : TEXT) if (t.equals(k)) text.put(t, e.getValue());
            }
            names = new String[nums.size()];
            values = new double[nums.size()];
            int i = 0;
            for (Map.Entry<String, Number> e : nums.entrySet()) {
                names[i] = name(e.getKey());
                values[i++] = e.getValue().doubleValue();
            }
        }

        private static Object number(double v) {
            return v == Math.rint(v) && Math.abs(v) < 1e15 ? (Object) (long) v : (Object) v;
        }

        @Override
        public Object get(Object key) {
            if (!(key instanceof String)) return null;
            int at = java.util.Arrays.binarySearch(names, key);
            return at >= 0 ? number(values[at]) : text.get(key);
        }

        @Override public boolean containsKey(Object key) { return get(key) != null; }

        @Override public int size() { return names.length + text.size(); }

        @Override
        public java.util.Set<Map.Entry<String, Object>> entrySet() {
            java.util.Set<Map.Entry<String, Object>> all = new java.util.LinkedHashSet<>();
            for (int i = 0; i < names.length; i++) all.add(new java.util.AbstractMap.SimpleImmutableEntry<>(names[i], number(values[i])));
            for (Map.Entry<String, Object> e : text.entrySet()) all.add(new java.util.AbstractMap.SimpleImmutableEntry<>(e));
            return java.util.Collections.unmodifiableSet(all);
        }
    }

    /** Numbers kept under dotted names, a list as its size ("profile.prestiges": 3), three levels deep at most. */
    private static void flatten(String at, Map<?, ?> m, Map<String, Object> out, int depth) {
        for (Map.Entry<?, ?> e : m.entrySet()) {
            String k = at + e.getKey();
            Object v = e.getValue();
            if (v instanceof Number) out.put(k, v);
            else if (v instanceof List) out.put(k, ((List<?>) v).size());
            else if (v instanceof Map && depth < 2) flatten(k + ".", (Map<?, ?>) v, out, depth + 1);
        }
    }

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
            stats.put(g, new Stats((Map<?, ?>) game));
        }
        // the other games' stats can be nested ("pit_stats_ptl": {"kills": ...}): flattened to "pit_stats_ptl.kills"
        if (all instanceof Map) for (String g : Games.keys()) {
            Object game = ((Map<?, ?>) all).get(g);
            if (!(game instanceof Map)) continue;
            Map<String, Object> flat = new LinkedHashMap<>();
            flatten("", (Map<?, ?>) game, flat, 0);
            if (!flat.isEmpty()) stats.put(g, new Stats(flat));
        }
        out.put("stats", stats);
        return out;
    }
}
