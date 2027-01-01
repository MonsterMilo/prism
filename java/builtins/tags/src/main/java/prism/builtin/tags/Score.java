package prism.builtin.tags;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import prism.api.json.Json;

/**
 * The sniper score: the points of a player's tags, plus a few signs in their Hypixel stats (a new
 * account, just logged in, status hidden, leaving games). Orange from 70, dark orange from 150, so a
 * Sniper or cheater tag is dark orange on its own. The account signs add up to 45 at most (low level), so
 * they never tint a row alone (most new players look like that), only on top of a tag or disconnects.
 */
final class Score {
    private Score() {}

    static final int NEW_ACCOUNT = 15, JUST_ON = 15, HIDDEN = 10;
    /** The share of final deaths that are disconnects before any point is given. */
    private static final double FREE_DC = 0.15;
    /** Final deaths with a cause; the rest of a player's final deaths are disconnects. */
    private static final String[] CAUSES = {"void", "entity_attack", "fall", "magic", "entity_explosion", "fire_tick", "fire",
            "projectile", "suffocation", "lava", "drowning", "block_explosion"};

    static int points(List<Tag> tags) {
        int p = 0;
        for (Tag t : tags) p += t.points;
        return p;
    }

    /** Points from a player's Hypixel profile ("player" of /v2/player), or 0 without one. */
    static int fromStats(Object player, long now) {
        int p = 0;
        for (int v : signs(player, now).values()) p += v;
        return p;
    }

    /** {@link #fromStats}'s points, each with why ("New account" 15), in order; empty without a profile. */
    static Map<String, Integer> signs(Object player, long now) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (!(player instanceof Map)) return out;
        int signs = 0;
        long first = Json.num(player, "firstLogin", 0).longValue();
        if (first > 0 && now - first < 365L * 24 * 60 * 60_000) out.put("New account", NEW_ACCOUNT);
        Object last = Json.at(player, "lastLogin");
        if (last == null) out.put("Status hidden", HIDDEN);
        else {
            long in = ((Number) last).longValue(), out2 = Json.num(player, "lastLogout", 0).longValue();
            if (in > out2 && now - in < 15 * 60_000) out.put("Just logged in", JUST_ON);
        }
        for (int v : out.values()) signs += v;
        int stars = Json.num(player, "achievements.bedwars_level", 0).intValue();
        if (stars < 100 && signs > 0) out.put("Under 100 stars", signs * 3 / 2 - signs);   // a low level with those signs is how alts look
        int[] f = finals(Json.obj(player, "stats.Bedwars"));
        int dc = disconnects(f);
        if (dc > 0) out.put("Disconnects " + Math.round(100.0 * f[1] / f[0]) + "%", dc);
        return out;
    }

    /**
     * From 40 final deaths: only disconnects above 15% of final deaths count (normal players sit around
     * 10-15%: leaving after losing their bed has no cause either). 5 points per % over that (at most
     * 100), plus 1 per 25 of those disconnects (at most 25): 29% alone is orange (70).
     */
    static int disconnects(Map<String, Object> bw) {
        return disconnects(finals(bw));
    }

    /** The same from {final deaths, disconnects}. */
    static int disconnects(int[] d) {
        if (d == null || d[0] < 40) return 0;   // too few to tell: one quit would be worth a lot
        double total = d[0], over = d[1] - total * FREE_DC;
        if (over <= 0) return 0;
        return (int) (Math.min(100, Math.round(5 * over * 100 / total)) + Math.min(25, Math.round(over / 25)));
    }

    /** {final deaths, disconnects among them}, or null without the stats split by cause. */
    static int[] finals(Map<String, Object> bw) {
        if (bw == null) return null;
        int total = Json.num(bw, "final_deaths_bedwars", 0).intValue();
        int caused = 0;
        boolean any = false;
        for (String c : CAUSES) {
            Object v = bw.get(c + "_final_deaths_bedwars");
            if (v instanceof Number) {
                caused += ((Number) v).intValue();
                any = true;
            }
        }
        return any ? new int[] {total, Math.max(0, total - caused)} : null;   // trimmed stats: can't tell
    }
}
