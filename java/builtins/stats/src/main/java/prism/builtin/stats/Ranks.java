package prism.builtin.stats;

import java.util.Locale;

import prism.api.json.Json;

/** A player's Hypixel rank as chat shows it ("§b[MVP§c+§b] "), from their player object. */
final class Ranks {
    private Ranks() {}

    static String prefix(Object player) {
        String custom = Json.str(player, "prefix");
        if (custom != null && !custom.isEmpty()) return custom + " ";
        String rank = upper(Json.str(player, "rank"));
        if ("YOUTUBER".equals(rank)) return "§c[§fYOUTUBE§c] ";
        if ("ADMIN".equals(rank)) return "§c[ADMIN] ";
        if ("GAME_MASTER".equals(rank)) return "§2[GM] ";
        String plus = "§" + code(Json.str(player, "rankPlusColor"), 'c');
        if ("SUPERSTAR".equals(upper(Json.str(player, "monthlyPackageRank")))) {
            char c = "AQUA".equals(upper(Json.str(player, "monthlyRankColor"))) ? 'b' : '6';
            return "§" + c + "[MVP" + plus + "++§" + c + "] ";
        }
        String pkg = upper(Json.str(player, "newPackageRank"));
        if (pkg == null) pkg = upper(Json.str(player, "packageRank"));
        if ("MVP_PLUS".equals(pkg)) return "§b[MVP" + plus + "+§b] ";
        if ("MVP".equals(pkg)) return "§b[MVP] ";
        if ("VIP_PLUS".equals(pkg)) return "§a[VIP§6+§a] ";
        if ("VIP".equals(pkg)) return "§a[VIP] ";
        return "";
    }

    /** The colour code a rank's name takes: the last colour in its prefix. */
    static String nameColour(String prefix) {
        int i = prefix.lastIndexOf('§', prefix.length() - 2);
        return i < 0 ? "§7" : prefix.substring(i, i + 2);
    }

    private static String upper(String s) { return s == null ? null : s.toUpperCase(Locale.ROOT); }

    private static final String[] NAMES = {"BLACK", "DARK_BLUE", "DARK_GREEN", "DARK_AQUA", "DARK_RED", "DARK_PURPLE", "GOLD", "GRAY",
        "DARK_GRAY", "BLUE", "GREEN", "AQUA", "RED", "LIGHT_PURPLE", "YELLOW", "WHITE"};

    private static char code(String colour, char otherwise) {
        if (colour == null) return otherwise;
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equalsIgnoreCase(colour)) return "0123456789abcdef".charAt(i);
        return otherwise;
    }
}
