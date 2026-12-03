package prism.builtin.tags;

import java.util.List;
import java.util.Map;

import prism.api.json.Json;

/**
 * The sniper score: the points of a player's tags, plus a few signs in their Hypixel stats (a new
 * account, just logged in, status hidden, leaving games). Light red from 50, dark red from 150, so a
 * Sniper or cheater tag is dark red on its own.
 */
final class Score {
    private Score() {}

    static final int NEW_ACCOUNT = 15, JUST_ON = 15, HIDDEN = 10;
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
        if (!(player instanceof Map)) return 0;
        int signs = 0;
        long first = Json.num(player, "firstLogin", 0).longValue();
        if (first > 0 && now - first < 365L * 24 * 60 * 60_000) signs += NEW_ACCOUNT;
        Object last = Json.at(player, "lastLogin");
        if (last == null) signs += HIDDEN;
        else {
            long in = ((Number) last).longValue(), out = Json.num(player, "lastLogout", 0).longValue();
            if (in > out && now - in < 15 * 60_000) signs += JUST_ON;
        }
        int stars = Json.num(player, "achievements.bedwars_level", 0).intValue();
        if (stars < 100) signs *= 2;   // a low level with those signs is how alts look
        return signs + disconnects(Json.obj(player, "stats.Bedwars"));
    }

    /**
     * From 20 final deaths and 3 disconnects: 7 points per % of final deaths that were disconnects (at
     * most 140), plus 1 per 20 disconnects (at most 50). Normal players sit around 1%.
     */
    static int disconnects(Map<String, Object> bw) {
        if (bw == null) return 0;
        double total = Json.num(bw, "final_deaths_bedwars", 0).doubleValue();
        if (total < 20) return 0;   // too few to tell
        double caused = 0;
        boolean any = false;
        for (String c : CAUSES) {
            Object v = bw.get(c + "_final_deaths_bedwars");
            if (v instanceof Number) {
                caused += ((Number) v).doubleValue();
                any = true;
            }
        }
        if (!any) return 0;   // trimmed stats: can't tell
        double dc = total - caused;
        if (dc < 3) return 0;
        return (int) (Math.min(140, Math.round(7 * dc * 100 / total)) + Math.min(50, Math.round(dc / 20)));
    }
}
