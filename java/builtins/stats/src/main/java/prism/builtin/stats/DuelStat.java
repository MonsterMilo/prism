package prism.builtin.stats;

import java.util.Locale;

/** The stats a column or name tag can show in Duels. */
enum DuelStat {
    TITLE("Title", "Title"),
    WLR("WLR", "WLR"),
    WINS("Wins", "Wins"),
    LOSSES("Losses", "Losses"),
    KDR("KDR", "KDR"),
    KILLS("Kills", "Kills"),
    WINSTREAK("Winstreak", "WS"),
    BEST("Best winstreak", "Best");

    final String label, heading;

    DuelStat(String label, String heading) {
        this.label = label;
        this.heading = heading;
    }

    static String[] labels() {
        String[] out = new String[values().length];
        for (int i = 0; i < out.length; i++) out[i] = values()[i].label;
        return out;
    }

    static DuelStat byLabel(String label) {
        for (DuelStat s : values()) if (s.label.equals(label)) return s;
        return null;
    }

    private static final double[] T_WLR = {20, 10, 7, 5, 4, 3, 2, 1.5, 1};
    private static final double[] T_KDR = {20, 10, 7, 5, 4, 3, 2, 1.5, 1};
    private static final double[] T_WINS = {100000, 50000, 25000, 10000, 5000, 2000, 1000, 500, 100};
    private static final double[] T_KILLS = {100000, 50000, 25000, 10000, 5000, 2000, 1000, 500, 100};
    private static final double[] T_WS = {500, 250, 100, 50, 25, 15, 10, 5, 3};

    String cell(Duels d, boolean colours) {
        switch (this) {
            case TITLE: {
                String t = d.title();
                return t.isEmpty() ? "§8-" : colours ? t : "§7" + t.replaceAll("§.", "");
            }
            case WLR: return num(d.wlr(), T_WLR, colours, true);
            case WINS: return num(d.wins, T_WINS, colours, false);
            case LOSSES: return "§7" + String.format(Locale.ROOT, "%,d", d.losses);
            case KDR: return num(d.kdr(), T_KDR, colours, true);
            case KILLS: return num(d.kills, T_KILLS, colours, false);
            case WINSTREAK: return d.winstreak < 0 ? "§8?" : num(d.winstreak, T_WS, colours, false);
            case BEST: return d.best < 0 ? "§8?" : num(d.best, T_WS, colours, false);
            default: return null;
        }
    }

    private static String num(double v, double[] steps, boolean colours, boolean ratio) {
        String text = ratio ? String.format(Locale.ROOT, "%.2f", v) : String.format(Locale.ROOT, "%,d", (long) v);
        return "§" + (colours ? Stat.tier(v, steps) : '7') + text;
    }
}
