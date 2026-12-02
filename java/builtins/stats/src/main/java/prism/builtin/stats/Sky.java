package prism.builtin.stats;

import java.util.Locale;
import java.util.Map;

import prism.api.json.Json;

/** One player's SkyWars stats from Hypixel's player API, overall or for the mode being played. */
final class Sky {
    /** The stats' suffix for a location mode: "teams_insane" -> "_team_insane" ("" for overall or unknown). */
    static String suffix(String mode) {
        if (mode == null) return "";
        String m = mode.toLowerCase(Locale.ROOT);
        if (m.startsWith("teams_")) m = "team_" + m.substring(6);
        return m.matches("(solo|team)_(normal|insane)") ? "_" + m : "";
    }

    final String level;
    final long kills, deaths, wins, losses, heads;

    private Sky(String level, long kills, long deaths, long wins, long losses, long heads) {
        this.level = level;
        this.kills = kills;
        this.deaths = deaths;
        this.wins = wins;
        this.losses = losses;
        this.heads = heads;
    }

    /** From the {@code player} object of Hypixel's reply; {@code suffix} picks a mode ("" for overall). */
    static Sky from(Object player, String suffix) {
        Map<String, Object> sw = Json.obj(player, "stats.SkyWars");
        Object shown = sw.get("levelFormattedWithBrackets");
        String level = shown instanceof String ? (String) shown : null;
        if (level == null && sw.get("levelFormatted") instanceof String) level = "[" + sw.get("levelFormatted") + "§r]";
        if (level == null) level = "§7[" + level(n(sw, "skywars_experience")) + "⋆]";
        return new Sky(level, n(sw, "kills" + suffix), n(sw, "deaths" + suffix), n(sw, "wins" + suffix),
                n(sw, "losses" + suffix), n(sw, "heads" + suffix));
    }

    /** The level for an amount of experience, when Hypixel doesn't send it formatted. */
    static int level(long exp) {
        long[] at = {0, 20, 70, 150, 250, 500, 1000, 2000, 3500, 6000, 10000, 15000};
        for (int i = at.length - 1; i >= 0; i--) {
            if (exp >= at[i]) return i == at.length - 1 ? (int) (12 + (exp - 15000) / 10000) : i + 1;
        }
        return 1;
    }

    /** The level as a number, for sorting ("[12⋆]" -> 12). */
    double levelValue() {
        String digits = level.replaceAll("§.", "").replaceAll("[^0-9]", "");
        return digits.isEmpty() ? 0 : Double.parseDouble(digits.substring(0, Math.min(6, digits.length())));
    }

    double kdr() { return ratio(kills, deaths); }
    double wlr() { return ratio(wins, losses); }

    private static long n(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    private static double ratio(long a, long b) { return b == 0 ? a : (double) a / b; }
}
