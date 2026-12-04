package prism.builtin.stats;

import java.util.Locale;

/** The stats a tab list column can show, with Hypixel's colours. */
enum Stat {
    NONE("None", ""),
    STARS("Stars", "Lvl"),
    FKDR("FKDR", "FKDR"),
    WLR("WLR", "WLR"),
    BBLR("BBLR", "BBLR"),
    KDR("KDR", "KDR"),
    FINALS("Finals", "Finals"),
    WINS("Wins", "Wins"),
    BEDS("Beds", "Beds"),
    KILLS("Kills", "Kills"),
    WINSTREAK("Winstreak", "WS"),
    GAMES("Games played", "Games"),
    INDEX("Index", "Index");

    final String label, heading;

    Stat(String label, String heading) {
        this.label = label;
        this.heading = heading;
    }

    static String[] labels() {
        String[] out = new String[values().length];
        for (int i = 0; i < out.length; i++) out[i] = values()[i].label;
        return out;
    }

    /** Every stat but None, for picks. */
    static String[] pickable() {
        String[] out = new String[values().length - 1];
        for (int i = 1; i < values().length; i++) out[i - 1] = values()[i].label;
        return out;
    }

    static Stat byLabel(String label) {
        for (Stat s : values()) if (s.label.equals(label)) return s;
        return NONE;
    }

    // colour steps, best first: dark purple (bold), pink, dark red (bold), red, gold, yellow, dark green, green, white
    private static final char[] TIER = {'5', 'd', '4', 'c', '6', 'e', '2', 'a', 'f'};
    private static final double[] T_FKDR = {100, 50, 30, 20, 10, 7, 5, 3, 1};
    private static final double[] T_WLR = {30, 15, 9, 6, 3, 2.1, 1.5, 0.9, 0.3};
    private static final double[] T_BBLR = {30, 15, 9, 6, 3, 2.1, 1.5, 0.9, 0.3};
    private static final double[] T_KDR = {30, 15, 9, 6, 4, 3, 2, 1.5, 1};
    private static final double[] T_FINALS = {100000, 50000, 25000, 15000, 7500, 5000, 2500, 1000, 500};
    private static final double[] T_WINS = {30000, 15000, 7500, 4500, 2250, 1500, 450, 300, 150};
    private static final double[] T_BEDS = {50000, 25000, 12500, 7500, 3750, 2500, 1250, 500, 250};
    private static final double[] T_KILLS = {100000, 50000, 25000, 15000, 7500, 5000, 2500, 1000, 500};
    private static final double[] T_WS = {500, 250, 100, 75, 50, 40, 25, 15, 5};
    private static final double[] T_GAMES = {50000, 25000, 15000, 10000, 5000, 2500, 1000, 500, 100};
    private static final double[] T_INDEX = {1000000, 300000, 100000, 30000, 10000, 3000, 1000, 300, 100};

    /** The cell for a player, coloured or plain. */
    String cell(Bedwars b, boolean colours) {
        switch (this) {
            case STARS: return colours ? starText(b.star) : "§7[" + b.star + symbol(b.star) + "]";
            case FKDR: return num(b.fkdr(), T_FKDR, colours, true);
            case WLR: return num(b.wlr(), T_WLR, colours, true);
            case BBLR: return num(b.bblr(), T_BBLR, colours, true);
            case KDR: return num(b.kdr(), T_KDR, colours, true);
            case FINALS: return num(b.finals, T_FINALS, colours, false);
            case WINS: return num(b.wins, T_WINS, colours, false);
            case BEDS: return num(b.beds, T_BEDS, colours, false);
            case KILLS: return num(b.kills, T_KILLS, colours, false);
            case WINSTREAK: return b.winstreak < 0 ? "§8?" : num(b.winstreak, T_WS, colours, false);
            case GAMES: return num(b.games, T_GAMES, colours, false);
            case INDEX: return num(Math.round(b.index()), T_INDEX, colours, false);
            default: return null;
        }
    }

    /** A value for sorting by this stat (higher is stronger). */
    double value(Bedwars b) {
        switch (this) {
            case STARS: return b.star;
            case FKDR: return b.fkdr();
            case WLR: return b.wlr();
            case BBLR: return b.bblr();
            case KDR: return b.kdr();
            case FINALS: return b.finals;
            case WINS: return b.wins;
            case BEDS: return b.beds;
            case KILLS: return b.kills;
            case WINSTREAK: return b.winstreak;
            case GAMES: return b.games;
            case INDEX: return b.index();
            default: return Double.NaN;
        }
    }

    private static String num(double v, double[] steps, boolean colours, boolean ratio) {
        String text = ratio ? String.format(Locale.ROOT, "%.2f", v) : String.format(Locale.ROOT, "%,d", (long) v);
        return code(v, steps, colours) + text;
    }

    /** A value's colour code: its step's colour, the dark top ones bold so they read on the tab's dark background. */
    static String code(double v, double[] steps, boolean colours) {
        if (!colours) return "§7";
        char c = tier(v, steps);
        return c == '5' || c == '4' ? "§" + c + "§l" : "§" + c;
    }

    static char tier(double v, double[] steps) {
        for (int i = 0; i < steps.length; i++) if (v >= steps[i]) return TIER[i];
        return '7';
    }

    // ------------------------------------------------------------------ stars, as Hypixel colours them

    private static final String BASE = "7f6b2349d5";
    private static final String[] PATTERNS = {
        "877ff78", "ffee666", "66ffb33", "55dd6ee", "bbff778", "ffaa222", "44ccdd5", "eeff888",
        "aa2266e", "bb33991", "ee66cc4", "993366e", "c4774cc", "999dcc4", "2add552", "cc442aa",
        "aaab991", "44ccb33", "11955d1", "ccaa399", "55cc66e"};   // prestiges 2000 to 4000

    static String symbol(int star) {
        return star < 1100 ? "✫" : star < 2100 ? "✪" : "⚝";
    }

    /** "[1234✪]" with each character in Hypixel's prestige colour. */
    static String starText(int star) {
        String text = "[" + star + symbol(star) + "]";
        int tier = star / 100, n = text.length();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) {
            char code;
            if (tier < 10) code = BASE.charAt(tier);
            else if (tier == 10) code = "c6eabd5".charAt(i % 7);
            else if (tier < 20) code = BASE.charAt(tier - 10);
            else {
                String p = tier - 20 < PATTERNS.length ? PATTERNS[tier - 20] : "c6eab9d";
                code = p.charAt(Math.round(i * (p.length() - 1) / (float) (n - 1)));
            }
            out.append('§').append(code).append(text.charAt(i));
        }
        return out.toString();
    }
}
