package prism.builtin.stats;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import prism.api.settings.ColumnOption;

/**
 * Everything a tab list column can show for a game: that game's stats, the player's network info
 * (all from the one player lookup), their ping (from Prism's server) and their guild (its own lookup, so it asks first).
 */
final class Columns {
    static final String GUILD_WARNING = "Guild uses an extra Hypixel lookup per player. Add it?";
    static final String MONTH_WARNING = "Monthly stats need an Aurora or Urchin key: one lookup per 10 players with Aurora,"
            + " one per player with Urchin. Add it?";

    /** What one player's cells are made from; any part may be null (not known, or another game). */
    static final class View {
        Bedwars bedwars;
        Duels duels;
        Sky sky;
        /** Another game's stats (flattened) and the mode being played, for {@link Games}. */
        Map<String, Object> other;
        String otherMode;
        Object player;
        /** Null while unknown; {@link Guilds#NONE} for no guild. */
        Guilds.Guild guild;
        boolean guildPending;
        /** The monthly period's changes: null while unknown, {@link Monthly#NO_KEY} with no key. */
        java.util.Map<String, Object> month;
        String prefix = "";
        /** Null while unknown; {@link Pings#NONE} when Luna has none. */
        Integer ping;
    }

    interface Cell {
        String of(View v, boolean colours);
    }

    /** One column: its option in the editor and how a cell is made. */
    static final class Col {
        final String label, heading, group;
        final Cell cell;
        final boolean guild, monthly, ping;

        Col(String label, String heading, String group, Cell cell, boolean guild) {
            this(label, heading, group, cell, guild, false, false);
        }

        Col(String label, String heading, String group, Cell cell, boolean guild, boolean monthly, boolean ping) {
            this.label = label;
            this.heading = heading;
            this.group = group;
            this.cell = cell;
            this.guild = guild;
            this.monthly = monthly;
            this.ping = ping;
        }

        String id(String game) { return game + "_" + label.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_"); }
    }

    static List<Col> bedwars() {
        List<Col> out = new ArrayList<>();
        for (Stat s : Stat.values()) {
            if (s == Stat.NONE) continue;
            out.add(new Col(s.label, s.heading, "Bed Wars", (v, c) -> v.bedwars == null ? null : s.cell(v.bedwars, c), false));
        }
        monthly(out);
        return withPlayer(out);
    }

    static List<Col> duels() {
        List<Col> out = new ArrayList<>();
        for (DuelStat s : DuelStat.values()) {
            out.add(new Col(s.label, s.heading, "Duels", (v, c) -> v.duels == null ? null : s.cell(v.duels, c), false));
        }
        return withPlayer(out);
    }

    /** Another game's fixed columns. */
    static List<Col> other(Games.Game g) {
        List<Col> out = new ArrayList<>();
        for (Games.Def d : g.defs) out.add(new Col(d.label, d.heading, g.name, (v, c) -> v.other == null ? null : d.cell(v.other, v.otherMode, c), false));
        return out;
    }

    static List<Col> skywars() {
        List<Col> out = new ArrayList<>();
        for (SkyStat s : SkyStat.values()) {
            out.add(new Col(s.label, s.heading, "SkyWars", (v, c) -> v.sky == null ? null : s.cell(v.sky, c), false));
        }
        return withPlayer(out);
    }

    // colour steps for a month's counts (ratios use the lifetime steps)
    private static final double[] M_FINALS = {5000, 2500, 1500, 1000, 500, 300, 150, 75, 25};
    private static final double[] M_WINS = {1500, 1000, 600, 400, 250, 150, 75, 30, 10};
    private static final double[] M_BEDS = {2500, 1500, 1000, 600, 400, 250, 125, 50, 15};
    private static final double[] M_GAMES = {3000, 2000, 1200, 800, 500, 300, 150, 60, 20};

    /** Bed Wars over the last 30 days or this month, from Aurora or Urchin. */
    private static void monthly(List<Col> out) {
        out.add(month("Monthly FKDR", "MFKDR", (b, c) -> Stat.FKDR.cell(b, c)));
        out.add(month("Monthly WLR", "MWLR", (b, c) -> Stat.WLR.cell(b, c)));
        out.add(month("Monthly finals", "MFinals", (b, c) -> num(b.finals, M_FINALS, c, false)));
        out.add(month("Monthly wins", "MWins", (b, c) -> num(b.wins, M_WINS, c, false)));
        out.add(month("Monthly beds", "MBeds", (b, c) -> num(b.beds, M_BEDS, c, false)));
        out.add(month("Monthly games", "MGames", (b, c) -> num(b.games, M_GAMES, c, false)));
    }

    private interface MonthCell {
        String of(Bedwars b, boolean colours);
    }

    private static Col month(String label, String heading, MonthCell cell) {
        return new Col(label, heading, "Monthly", (v, c) -> {
            if (v.month == null) return "§8…";
            if (v.month == Monthly.UNKNOWN) return "§8?";
            Bedwars b = Monthly.stats(v.month, v.prefix);
            return b == null ? "§8-" : cell.of(b, c);
        }, false, true, false);
    }

    private static final double[] T_LEVEL = {300, 250, 200, 150, 100, 75, 50, 25, 10};
    private static final double[] T_AP = {20000, 15000, 12000, 10000, 8000, 6000, 4000, 2000, 1000};
    private static final double[] T_QUESTS = {10000, 5000, 3000, 2000, 1000, 500, 250, 100, 25};

    /** Columns every game has: the player's network info, then their guild. */
    private static List<Col> withPlayer(List<Col> out) {
        out.add(new Col("Network level", "NWL", "Player", (v, c) -> v.player == null ? null
                : num(networkLevel(n(v.player, "networkExp")), T_LEVEL, c, false), false));
        out.add(new Col("Karma", "Karma", "Player", (v, c) -> v.player == null ? null
                : "§d" + String.format(Locale.ROOT, "%,d", n(v.player, "karma")), false));
        out.add(new Col("Achievement points", "AP", "Player", (v, c) -> v.player == null ? null
                : num(n(v.player, "achievementPoints"), T_AP, c, false), false));
        out.add(new Col("Quests", "Quests", "Player", (v, c) -> v.player == null ? null
                : num(n(v.player, Trim.QUESTS), T_QUESTS, c, false), false));
        out.add(new Col("First login", "Joined", "Player", (v, c) -> v.player == null ? null : year(n(v.player, "firstLogin")), false));
        out.add(new Col("Ranks gifted", "Gifted", "Player", (v, c) -> v.player == null ? null
                : num(n(v.player, Trim.GIFTED), T_QUESTS, c, false), false));
        out.add(new Col("Ping", "Ping", "Player", (v, c) -> Pings.cell(v.ping, c), false, false, true));
        out.add(new Col("Guild", "Guild", "Guild", (v, c) -> {
            if (v.guild == null) return v.guildPending ? "§8…" : null;
            if (v.guild == Guilds.NONE) return "§8-";
            String shown = v.guild.tag.isEmpty() ? v.guild.name : "[" + v.guild.tag + "]";
            return "§" + (c ? v.guild.colour : '7') + shown;
        }, true));
        return out;
    }

    static Col find(List<Col> cols, String label) {
        for (Col c : cols) if (c.label.equals(label)) return c;
        return null;
    }

    static String[] labels(List<Col> cols) {
        String[] out = new String[cols.size()];
        for (int i = 0; i < out.length; i++) out[i] = cols.get(i).label;
        return out;
    }

    /** The editor's options, with each column's cells for the three example players. */
    static List<ColumnOption> options(List<Col> cols) {
        View[] views = samples();
        List<ColumnOption> out = new ArrayList<>();
        for (Col c : cols) {
            String[] cells = new String[views.length];
            for (int i = 0; i < views.length; i++) {
                String s = c.cell.of(views[i], true);
                cells[i] = s == null ? "§8-" : s;
            }
            ColumnOption o = ColumnOption.of(c.label, c.heading, c.group, cells);
            out.add(c.guild ? o.warn(GUILD_WARNING) : c.monthly ? o.warn(MONTH_WARNING) : o);
        }
        return out;
    }

    /** Network level from network experience (Hypixel's formula). */
    static double networkLevel(long exp) { return Math.floor(Math.sqrt(2.0 * exp + 30625) / 50 - 2.5); }

    private static String year(long millis) {
        if (millis <= 0) return "§8?";
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        cal.setTimeInMillis(millis);
        return "§7" + cal.get(Calendar.YEAR);
    }

    private static long n(Object player, String key) {
        Object v = player instanceof Map ? ((Map<?, ?>) player).get(key) : null;
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    private static String num(double v, double[] steps, boolean colours, boolean ratio) {
        String text = ratio ? String.format(Locale.ROOT, "%.2f", v) : String.format(Locale.ROOT, "%,d", (long) v);
        return Stat.code(v, steps, colours) + text;
    }

    // ------------------------------------------------------------------ the editor's example players

    private static View[] samples() {
        Object[][] p = {
            // networkExp, karma, AP, quests, firstLogin, gifted, BW exp, finals, fdeaths, wins, losses, beds, bedsLost, kills, deaths, ws
            {28_000_000L, 9_500_000L, 9_870L, 1_420L, 1_420_000_000_000L, 12L, 500_000L * 10 + 20_000, 17_740L, 6_500L, 7_944L, 6_150L, 9_800L, 4_200L, 21_000L, 14_000L, 12L},
            {9_000_000L, 2_100_000L, 4_310L, 380L, 1_560_000_000_000L, 0L, 487_000L * 4 + 180_000, 2_430L, 757L, 970L, 724L, 1_900L, 900L, 3_400L, 2_600L, 4L},
            {1_200_000L, 140_000L, 1_020L, 40L, 1_690_000_000_000L, 0L, 487_000L / 2, 381L, 907L, 176L, 880L, 300L, 600L, 900L, 1_300L, 0L}};
        long[] duelWins = {12_000, 1_300, 210}, duelLosses = {3_100, 900, 300};
        String[] sky = {"§6[24⋆]", "§f[13⋆]", "§7[5⋆]"};
        long[][] skyStats = {{9_400, 4_100, 2_300, 4_000, 3_200}, {1_800, 2_000, 310, 1_900, 240}, {120, 300, 15, 290, 4}};
        long[][] month = {{1_240, 52, 410, 70, 610, 480}, {160, 41, 52, 38, 120, 90}, {0, 0, 0, 0, 0, 0}};
        String[][] guilds = {{"Prism", "PRSM", "GOLD"}, {"Sky Blocks", "SKY", "DARK_AQUA"}, null};
        View[] out = new View[3];
        for (int i = 0; i < 3; i++) {
            Map<String, Object> player = new LinkedHashMap<>();
            player.put("networkExp", p[i][0]);
            player.put("karma", p[i][1]);
            player.put("achievementPoints", p[i][2]);
            player.put(Trim.QUESTS, p[i][3]);
            player.put("firstLogin", p[i][4]);
            player.put(Trim.GIFTED, p[i][5]);
            Map<String, Object> bw = new LinkedHashMap<>();
            bw.put("Experience", p[i][6]);
            bw.put("final_kills_bedwars", p[i][7]);
            bw.put("final_deaths_bedwars", p[i][8]);
            bw.put("wins_bedwars", p[i][9]);
            bw.put("losses_bedwars", p[i][10]);
            bw.put("beds_broken_bedwars", p[i][11]);
            bw.put("beds_lost_bedwars", p[i][12]);
            bw.put("kills_bedwars", p[i][13]);
            bw.put("deaths_bedwars", p[i][14]);
            bw.put("games_played_bedwars", (Long) p[i][9] + (Long) p[i][10]);
            bw.put("winstreak", p[i][15]);
            Map<String, Object> du = new LinkedHashMap<>();
            du.put("wins", duelWins[i] * 2);
            du.put("losses", duelLosses[i]);
            du.put("kills", duelWins[i] * 2 + 50);
            du.put("deaths", duelLosses[i]);
            du.put("current_winstreak", 3L - i);
            du.put("best_overall_winstreak", 40L - i * 15);
            Map<String, Object> sw = new LinkedHashMap<>();
            sw.put("levelFormattedWithBrackets", sky[i]);
            sw.put("kills", skyStats[i][0]);
            sw.put("deaths", skyStats[i][1]);
            sw.put("wins", skyStats[i][2]);
            sw.put("losses", skyStats[i][3]);
            sw.put("heads", skyStats[i][4]);
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("Bedwars", bw);
            stats.put("Duels", du);
            stats.put("SkyWars", sw);
            player.put("stats", stats);
            View v = new View();
            v.player = player;
            v.bedwars = Bedwars.from(player, "");
            v.duels = Duels.from(player, "");
            v.sky = Sky.from(player, "");
            String[] g = guilds[i];
            v.guild = g == null ? Guilds.NONE : new Guilds.Guild(g[0], g[1], Ranks.code(g[2], '7'), 40 - i * 15);
            long[] m = month[i];   // finals, final deaths, wins, losses, beds, games
            Map<String, Object> mo = new LinkedHashMap<>();
            mo.put("final_kills_bedwars", m[0]);
            mo.put("final_deaths_bedwars", m[1]);
            mo.put("wins_bedwars", m[2]);
            mo.put("losses_bedwars", m[3]);
            mo.put("beds_broken_bedwars", m[4]);
            mo.put("games_played_bedwars", m[5]);
            v.month = mo;
            v.ping = new int[] {42, 118, 231}[i];
            out[i] = v;
        }
        return out;
    }
}
