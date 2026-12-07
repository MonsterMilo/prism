package prism.builtin.stats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import prism.api.json.Json;

/**
 * Stats for Hypixel's other games where a player's stats say how good they are (PvP and score games):
 * a few fixed columns each, from the same player lookup. Games of luck or of many small minigames
 * (Arcade, Zombies, Turbo Kart Racers) and the classic ones nobody plays (Walls, VampireZ) are left out.
 */
final class Games {
    /** Reads a number from a game's stats ({@code s}, flattened: "pit_stats_ptl.kills") for a mode. */
    interface Value {
        double of(Map<String, Object> s, String mode);
    }

    /** One column: label, heading, how it's read, colour steps, and whether it's a ratio. */
    static final class Def {
        final String label, heading;
        final Value value;
        final double[] steps;
        final boolean ratio;
        /** Drawn as is (a level with its own text), not as a number. */
        final Level level;

        Def(String label, String heading, Value value, double[] steps, boolean ratio, Level level) {
            this.label = label;
            this.heading = heading;
            this.value = value;
            this.steps = steps;
            this.ratio = ratio;
            this.level = level;
        }

        String cell(Map<String, Object> s, String mode, boolean colours) {
            double v = value.of(s, mode);
            if (level != null) return level.text(v, colours);
            String text = ratio ? String.format(Locale.ROOT, "%.2f", v) : String.format(Locale.ROOT, "%,d", (long) v);
            return Stat.code(v, steps, colours) + text;
        }
    }

    interface Level {
        String text(double v, boolean colours);
    }

    /** One game: its Mod API type, its name, where its stats are in the player object, and its columns. */
    static final class Game {
        final String type, name, key;
        final List<Def> defs;

        Game(String type, String name, String key, Def... defs) {
            this.type = type;
            this.name = name;
            this.key = key;
            this.defs = Arrays.asList(defs);
        }

        /** This game's stats in a trimmed player object, or null when they never played it. */
        Map<String, Object> stats(Object player) {
            Map<String, Object> s = Json.obj(player, "stats." + key);
            return s == null || s.isEmpty() ? null : s;
        }
    }

    // colour steps (best first), like the other games'
    private static final double[] KDR = {10, 6, 4, 3, 2, 1.5, 1, 0.75, 0.5};
    private static final double[] WLR = {5, 3, 2, 1.5, 1, 0.75, 0.5, 0.3, 0.15};
    private static final double[] WIN_PCT = {80, 65, 50, 40, 30, 20, 12, 6, 2};
    private static final double[] KILLS = {100000, 50000, 25000, 10000, 5000, 2500, 1000, 500, 100};
    private static final double[] WINS = {10000, 5000, 2500, 1000, 500, 250, 100, 50, 10};
    private static final double[] SCORE = {100000, 50000, 25000, 10000, 5000, 2500, 1000, 250, 50};

    static final List<Game> ALL = Arrays.asList(
        new Game("MURDER_MYSTERY", "Murder Mystery", "MurderMystery",
            count("Wins", "Wins", "wins", WINS), pct("Win %", "Win%", "wins", "games"),
            count("Kills", "Kills", "kills", KILLS), ratio("KDR", "KDR", "kills", "deaths", KDR)),
        new Game("WALLS3", "Mega Walls", "Walls3",
            ratio("FKDR", "FKDR", "final_kills", "final_deaths", KDR), count("Finals", "Finals", "final_kills", KILLS),
            count("Wins", "Wins", "wins", WINS), ratio("WLR", "WLR", "wins", "losses", WLR)),
        new Game("UHC", "UHC", "UHC",
            new Def("Stars", "Stars", (s, m) -> n(s, "score"), null, false, Games::uhcStars),
            new Def("KDR", "KDR", (s, m) -> div(n(s, "kills") + n(s, "kills_solo"), n(s, "deaths") + n(s, "deaths_solo")), KDR, true, null),
            new Def("Wins", "Wins", (s, m) -> n(s, "wins") + n(s, "wins_solo"), WINS, false, null)),
        new Game("SPEED_UHC", "Speed UHC", "SpeedUHC",
            count("Score", "Score", "score", SCORE), count("Wins", "Wins", "wins", WINS),
            ratio("KDR", "KDR", "kills", "deaths", KDR), ratio("WLR", "WLR", "wins", "losses", WLR)),
        new Game("SURVIVAL_GAMES", "Blitz", "HungerGames",
            new Def("Wins", "Wins", (s, m) -> n(s, "wins") + n(s, "wins_teams"), WINS, false, null),
            count("Kills", "Kills", "kills", KILLS), ratio("KDR", "KDR", "kills", "deaths", KDR)),
        new Game("PIT", "Pit", "Pit",
            new Def("Prestige", "Prestige", (s, m) -> n(s, "profile.prestiges"), null, false, Games::prestige),
            count("Kills", "Kills", "pit_stats_ptl.kills", KILLS), ratio("KDR", "KDR", "pit_stats_ptl.kills", "pit_stats_ptl.deaths", KDR)),
        new Game("WOOL_GAMES", "Wool Games", "WoolGames",
            new Def("Level", "Level", (s, m) -> n(s, "progression.experience"), null, false, Games::woolLevel),
            new Def("Wins", "Wins", (s, m) -> n(s, wool(m) + (wool(m).startsWith("capture") ? "participated_wins" : "wins")), WINS, false, null),
            new Def("KDR", "KDR", (s, m) -> div(n(s, wool(m) + "kills"), n(s, wool(m) + "deaths")), KDR, true, null)),
        new Game("BUILD_BATTLE", "Build Battle", "BuildBattle",
            count("Score", "Score", "score", SCORE), count("Wins", "Wins", "wins", WINS), pct("Win %", "Win%", "wins", "games_played")),
        new Game("TNTGAMES", "TNT Games", "TNTGames",
            count("Wins", "Wins", "wins", WINS),
            new Def("Mode wins", "Mode", (s, m) -> n(s, "wins_" + tnt(m)), WINS, false, null),
            new Def("KDR", "KDR", (s, m) -> div(n(s, "kills_" + tnt(m)), n(s, "deaths_" + tnt(m))), KDR, true, null)),
        new Game("SUPER_SMASH", "Smash Heroes", "SuperSmash",
            new Def("Level", "Level", (s, m) -> n(s, "smashLevel"), null, false, (v, c) -> (c ? "§e" : "§7") + (long) v),
            ratio("KDR", "KDR", "kills", "deaths", KDR), count("Wins", "Wins", "wins", WINS), ratio("WLR", "WLR", "wins", "losses", WLR)),
        new Game("ARENA", "Arena Brawl", "Arena",
            new Def("Wins", "Wins", (s, m) -> sum(s, "wins_"), WINS, false, null),
            new Def("WLR", "WLR", (s, m) -> div(sum(s, "wins_"), sum(s, "losses_")), WLR, true, null),
            new Def("KDR", "KDR", (s, m) -> div(sum(s, "kills_"), sum(s, "deaths_")), KDR, true, null)),
        new Game("QUAKECRAFT", "Quakecraft", "Quake",
            new Def("Kills", "Kills", (s, m) -> n(s, "kills") + n(s, "kills_teams"), KILLS, false, null),
            new Def("KDR", "KDR", (s, m) -> div(n(s, "kills") + n(s, "kills_teams"), n(s, "deaths") + n(s, "deaths_teams")), KDR, true, null),
            new Def("Wins", "Wins", (s, m) -> n(s, "wins") + n(s, "wins_teams"), WINS, false, null)),
        new Game("PAINTBALL", "Paintball", "Paintball",
            count("Kills", "Kills", "kills", KILLS), ratio("KDR", "KDR", "kills", "deaths", KDR), count("Wins", "Wins", "wins", WINS)),
        new Game("MCGO", "Cops and Crims", "MCGO",
            new Def("Kills", "Kills", (s, m) -> n(s, "kills") + n(s, "kills_deathmatch"), KILLS, false, null),
            new Def("KDR", "KDR", (s, m) -> div(n(s, "kills") + n(s, "kills_deathmatch"), n(s, "deaths") + n(s, "deaths_deathmatch")), KDR, true, null),
            new Def("Wins", "Wins", (s, m) -> n(s, "game_wins") + n(s, "game_wins_deathmatch"), WINS, false, null)),
        new Game("BATTLEGROUND", "Warlords", "Battleground",
            count("Wins", "Wins", "wins", WINS), ratio("KDR", "KDR", "kills", "deaths", KDR), ratio("WLR", "WLR", "wins", "losses", WLR)));

    /** The game for a Mod API type ("WALLS3"), or null. */
    static Game byType(String type) {
        if (type == null) return null;
        for (Game g : ALL) if (g.type.equalsIgnoreCase(type)) return g;
        return null;
    }

    /** Where the player object's stats are kept, for Trim. */
    static List<String> keys() {
        List<String> out = new ArrayList<>();
        for (Game g : ALL) out.add(g.key);
        return out;
    }

    // ------------------------------------------------------------------ columns made the same way

    private static Def count(String label, String heading, String key, double[] steps) {
        return new Def(label, heading, (s, m) -> n(s, key), steps, false, null);
    }

    private static Def ratio(String label, String heading, String top, String bottom, double[] steps) {
        return new Def(label, heading, (s, m) -> div(n(s, top), n(s, bottom)), steps, true, null);
    }

    private static Def pct(String label, String heading, String wins, String games) {
        return new Def(label, heading, (s, m) -> {
            double g = n(s, games);
            return g <= 0 ? 0 : 100 * n(s, wins) / g;
        }, WIN_PCT, false, (v, c) -> Stat.code(v, WIN_PCT, c) + String.format(Locale.ROOT, "%.0f%%", v));
    }

    // ------------------------------------------------------------------ modes

    /** Wool Games keeps each game's stats apart: "wool_wars.stats.", "sheep_wars.stats.", "capture_the_wool.stats.". */
    static String wool(String mode) {
        String m = mode == null ? "" : mode.toLowerCase(Locale.ROOT);
        if (m.startsWith("sheep")) return "sheep_wars.stats.";
        if (m.startsWith("capture")) return "capture_the_wool.stats.";
        return "wool_wars.stats.";
    }

    /** TNT Games' stat suffix for a mode: TNT Run, PVP Run, Bow Spleef, Wizards ("capture") or TNT Tag. */
    static String tnt(String mode) {
        String m = mode == null ? "" : mode.toUpperCase(Locale.ROOT);
        if (m.contains("PVP")) return "pvprun";
        if (m.contains("BOW")) return "bowspleef";
        if (m.contains("CAPTURE") || m.contains("WIZARD")) return "capture";
        if (m.contains("TAG")) return "tntag";
        return "tntrun";
    }

    // ------------------------------------------------------------------ levels

    private static final long[] UHC_SCORE = {0, 10, 60, 210, 460, 960, 1710, 2710, 5210, 10210, 13210, 16210, 19210, 22210, 25210};

    static String uhcStars(double score, boolean colours) {
        int stars = 1;
        for (int i = 0; i < UHC_SCORE.length; i++) if (score >= UHC_SCORE[i]) stars = i + 1;
        return (colours ? "§6" : "§7") + "[" + stars + "✫]";
    }

    /** Wool Games: 1,000, 2,000, 3,000 and 4,000 XP for the first levels, then 5,000 each; 100 levels a prestige. */
    static int woolLevelOf(double xp) {
        long per = 490_000;
        long prestiges = (long) (xp / per);
        double rest = xp - prestiges * per;
        long[] first = {1000, 2000, 3000, 4000};
        int level = 1;
        for (long need : first) {
            if (rest < need) return (int) (prestiges * 100 + level);
            rest -= need;
            level++;
        }
        return (int) (prestiges * 100 + level + (long) (rest / 5000));
    }

    static String woolLevel(double xp, boolean colours) {
        return (colours ? "§b" : "§7") + "[" + woolLevelOf(xp) + "✫]";
    }

    static String prestige(double prestiges, boolean colours) {
        int p = (int) prestiges;
        String text = p == 0 ? "0" : roman(p);
        String colour = !colours ? "§7" : p >= 30 ? "§c" : p >= 20 ? "§d" : p >= 15 ? "§5" : p >= 10 ? "§6" : p >= 5 ? "§e" : p >= 1 ? "§9" : "§7";
        return colour + text;
    }

    static String roman(int n) {
        int[] v = {50, 40, 10, 9, 5, 4, 1};
        String[] s = {"L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < v.length; i++) while (n >= v[i]) { out.append(s[i]); n -= v[i]; }
        return out.toString();
    }

    // ------------------------------------------------------------------ numbers

    static double n(Map<String, Object> s, String key) {
        Object v = s.get(key);
        return v instanceof Number ? ((Number) v).doubleValue() : 0;
    }

    /** All stats whose names start with {@code prefix} added up ("wins_" for Arena's three modes). */
    private static double sum(Map<String, Object> s, String prefix) {
        double t = 0;
        for (Map.Entry<String, Object> e : s.entrySet())
            if (e.getKey().startsWith(prefix) && e.getValue() instanceof Number) t += ((Number) e.getValue()).doubleValue();
        return t;
    }

    private static double div(double a, double b) { return b == 0 ? a : a / b; }
}
