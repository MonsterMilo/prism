package prism.builtin.stats;

import java.util.Locale;

/** The stats a column or name tag can show in SkyWars. */
enum SkyStat {
    LEVEL("Level", "Lvl"),
    KDR("KDR", "KDR"),
    WLR("WLR", "WLR"),
    KILLS("Kills", "Kills"),
    WINS("Wins", "Wins"),
    DEATHS("Deaths", "Deaths"),
    LOSSES("Losses", "Losses"),
    HEADS("Heads", "Heads");

    final String label, heading;

    SkyStat(String label, String heading) {
        this.label = label;
        this.heading = heading;
    }

    static String[] labels() {
        String[] out = new String[values().length];
        for (int i = 0; i < out.length; i++) out[i] = values()[i].label;
        return out;
    }

    static SkyStat byLabel(String label) {
        for (SkyStat s : values()) if (s.label.equals(label)) return s;
        return null;
    }

    private static final double[] T_KDR = {10, 6, 4, 3, 2, 1.5, 1, 0.75, 0.5};
    private static final double[] T_WLR = {1, 0.6, 0.4, 0.3, 0.2, 0.15, 0.1, 0.05, 0.02};
    private static final double[] T_KILLS = {100000, 50000, 25000, 10000, 5000, 2500, 1000, 500, 100};
    private static final double[] T_WINS = {25000, 10000, 5000, 2500, 1000, 500, 250, 100, 25};

    String cell(Sky s, boolean colours) {
        switch (this) {
            case LEVEL: return colours ? s.level : "§7" + s.level.replaceAll("§.", "");
            case KDR: return num(s.kdr(), T_KDR, colours, true);
            case WLR: return num(s.wlr(), T_WLR, colours, true);
            case KILLS: return num(s.kills, T_KILLS, colours, false);
            case WINS: return num(s.wins, T_WINS, colours, false);
            case DEATHS: return "§7" + String.format(Locale.ROOT, "%,d", s.deaths);
            case LOSSES: return "§7" + String.format(Locale.ROOT, "%,d", s.losses);
            case HEADS: return num(s.heads, T_KILLS, colours, false);
            default: return null;
        }
    }

    private static String num(double v, double[] steps, boolean colours, boolean ratio) {
        String text = ratio ? String.format(Locale.ROOT, "%.2f", v) : String.format(Locale.ROOT, "%,d", (long) v);
        return "§" + (colours ? Stat.tier(v, steps) : '7') + text;
    }
}
