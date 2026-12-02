package prism.builtin.stats;

import java.util.Locale;
import java.util.Map;

import prism.api.json.Json;

/** One player's Bed Wars stats from Hypixel's player API, overall or for one mode. */
final class Bedwars {
    /** Hypixel's names for the modes' stats ("eight_two_final_kills_bedwars"), by location mode. */
    static String prefix(String mode) {
        if (mode == null) return "";
        switch (mode.toUpperCase(Locale.ROOT)) {
            case "BEDWARS_EIGHT_ONE": return "eight_one_";
            case "BEDWARS_EIGHT_TWO": return "eight_two_";
            case "BEDWARS_FOUR_THREE": return "four_three_";
            case "BEDWARS_FOUR_FOUR": return "four_four_";
            case "BEDWARS_TWO_FOUR": return "two_four_";
            default: return "";
        }
    }

    final String name;
    final int star;
    final long finals, finalDeaths, wins, losses, beds, bedsLost, kills, deaths, games;
    /** -1 when the player hides it (Hypixel leaves it out). */
    final long winstreak;

    private Bedwars(String name, int star, long finals, long finalDeaths, long wins, long losses, long beds, long bedsLost,
                    long kills, long deaths, long games, long winstreak) {
        this.name = name;
        this.star = star;
        this.finals = finals;
        this.finalDeaths = finalDeaths;
        this.wins = wins;
        this.losses = losses;
        this.beds = beds;
        this.bedsLost = bedsLost;
        this.kills = kills;
        this.deaths = deaths;
        this.games = games;
        this.winstreak = winstreak;
    }

    /** From the {@code player} object of Hypixel's reply; {@code prefix} picks a mode ("" for overall). */
    static Bedwars from(Object player, String prefix) {
        Map<String, Object> bw = Json.obj(player, "stats.Bedwars");
        long exp = n(bw, "Experience");
        Object ws = bw.get(prefix + "winstreak");
        return new Bedwars(Json.str(player, "displayname"), level(exp),
                n(bw, prefix + "final_kills_bedwars"), n(bw, prefix + "final_deaths_bedwars"),
                n(bw, prefix + "wins_bedwars"), n(bw, prefix + "losses_bedwars"),
                n(bw, prefix + "beds_broken_bedwars"), n(bw, prefix + "beds_lost_bedwars"),
                n(bw, prefix + "kills_bedwars"), n(bw, prefix + "deaths_bedwars"),
                n(bw, prefix + "games_played_bedwars"), ws instanceof Number ? ((Number) ws).longValue() : -1);
    }

    private static long n(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    /**
     * The Bed Wars level for an amount of experience: 487,000 per prestige of 100 levels, where the
     * first four levels cost 500, 1,000, 2,000 and 3,500 and every other one 5,000.
     */
    static int level(long exp) {
        long prestiges = exp / 487_000;
        long rest = exp % 487_000;
        int level = 0;
        long[] first = {500, 1000, 2000, 3500};
        for (long cost : first) {
            if (rest < cost) return (int) (prestiges * 100 + level);
            rest -= cost;
            level++;
        }
        return (int) (prestiges * 100 + level + rest / 5000);
    }

    double fkdr() { return ratio(finals, finalDeaths); }
    double wlr() { return ratio(wins, losses); }
    double bblr() { return ratio(beds, bedsLost); }
    double kdr() { return ratio(kills, deaths); }

    /** Stars times FKDR squared: one number for how strong someone is. */
    double index() { return star * fkdr() * fkdr(); }

    private static double ratio(long a, long b) { return b == 0 ? a : (double) a / b; }
}
