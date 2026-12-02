package prism.builtin.stats;

import java.util.Locale;
import java.util.Map;

import prism.api.json.Json;

/** One player's Duels stats from Hypixel's player API, overall or for the mode being played. */
final class Duels {
    /** The stats' prefix for a location mode: "DUELS_BRIDGE_DUEL" -> "bridge_duel_" ("" for overall or not Duels). */
    static String prefix(String mode) {
        if (mode == null || !mode.toUpperCase(Locale.ROOT).startsWith("DUELS_")) return "";
        return mode.substring(6).toLowerCase(Locale.ROOT) + "_";
    }

    /** The title group a mode counts towards ("bridge_doubles_" -> "bridge"): its wins decide the division. */
    static String group(String prefix) {
        if (prefix.isEmpty()) return "";
        return prefix.substring(0, prefix.indexOf('_'));
    }

    final long wins, losses, kills, deaths, groupWins;
    /** -1 when the player hides it. */
    final long winstreak, best;
    final boolean overall;

    private Duels(long wins, long losses, long kills, long deaths, long groupWins, long winstreak, long best, boolean overall) {
        this.wins = wins;
        this.losses = losses;
        this.kills = kills;
        this.deaths = deaths;
        this.groupWins = groupWins;
        this.winstreak = winstreak;
        this.best = best;
        this.overall = overall;
    }

    /** From the {@code player} object of Hypixel's reply; {@code prefix} picks a mode ("" for overall). */
    static Duels from(Object player, String prefix) {
        Map<String, Object> d = Json.obj(player, "stats.Duels");
        if (prefix.isEmpty()) {
            return new Duels(n(d, "wins"), n(d, "losses"), n(d, "kills"), n(d, "deaths"), n(d, "wins"),
                    opt(d, "current_winstreak"), opt(d, "best_overall_winstreak"), true);
        }
        String mode = prefix.substring(0, prefix.length() - 1);
        // The Bridge counts its kills as "bridge_kills"
        boolean bridge = mode.startsWith("bridge");
        long kills = bridge ? n(d, prefix + "bridge_kills") : n(d, prefix + "kills");
        long deaths = bridge ? n(d, prefix + "bridge_deaths") : n(d, prefix + "deaths");
        String g = group(prefix) + "_";
        long groupWins = 0;
        for (Map.Entry<String, Object> e : d.entrySet()) {
            String k = e.getKey();
            if (k.startsWith(g) && k.endsWith("_wins") && e.getValue() instanceof Number) groupWins += ((Number) e.getValue()).longValue();
        }
        return new Duels(n(d, prefix + "wins"), n(d, prefix + "losses"), kills, deaths, groupWins,
                opt(d, "current_winstreak_mode_" + mode), opt(d, "best_winstreak_mode_" + mode), false);
    }

    private static long n(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    private static long opt(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : -1;
    }

    double wlr() { return ratio(wins, losses); }
    double kdr() { return ratio(kills, deaths); }

    private static double ratio(long a, long b) { return b == 0 ? a : (double) a / b; }

    // ------------------------------------------------------------------ titles

    /** Wins for each division in one mode (overall needs twice as many), and how they're shown. */
    private static final long[] AT = {50, 100, 250, 500, 1000, 2000, 5000, 10000, 25000, 50000, 100000};
    private static final String[] NAMES = {"Rookie", "Iron", "Gold", "Diamond", "Master", "Legend", "Grandmaster",
        "Godlike", "Celestial", "Divine", "Ascended"};
    private static final String COLOURS = "8f6324e5bdc";

    /** "§6Gold III", bold from Legend up; "" below Rookie. */
    String title() {
        long w = groupWins / (overall ? 2 : 1);
        int div = -1;
        for (int i = 0; i < AT.length; i++) if (w >= AT[i]) div = i;
        if (div < 0) return "";
        long step = div + 1 < AT.length ? (AT[div + 1] - AT[div]) / 5 : 10000;
        int level = (int) Math.min(div + 1 < AT.length ? 5 : 50, 1 + (w - AT[div]) / step);
        return "§" + COLOURS.charAt(div) + (div >= 5 ? "§l" : "") + NAMES[div] + (level > 1 ? " " + roman(level) : "");
    }

    /** The division's rank, for sorting (wins in the title's group). */
    double titleValue() { return groupWins; }

    static String roman(int n) {
        int[] v = {50, 40, 10, 9, 5, 4, 1};
        String[] r = {"L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < v.length; i++) while (n >= v[i]) {
            out.append(r[i]);
            n -= v[i];
        }
        return out.toString();
    }
}
