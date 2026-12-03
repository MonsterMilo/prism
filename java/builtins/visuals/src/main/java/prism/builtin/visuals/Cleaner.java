package prism.builtin.visuals;

import java.util.Locale;
import java.util.regex.Pattern;

import prism.api.event.ChatReceiveEvent;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * Tidies the server's chat: shorter channel names (keeping names clickable), and lobby joins, ads
 * and gg lines hidden. Player chat without a rank can be shown in white.
 */
final class Cleaner {
    private static final Pattern JOIN = Pattern.compile(
            "^(>>> )?(\\[[^\\]]+\\] )?[A-Za-z0-9_]{1,16} [a-z ]{2,30} (into )?the lobby!( <<<)?$");
    private static final Pattern CHANNEL = Pattern.compile("^((?:§.)*)(Party|Guild|Officer|Friend)( (?:§.)*)>");
    private static final Pattern GG = Pattern.compile("^(gg+|gf|ggs|gg ?wp|good ?game|wp)[.! ]*$");

    private Setting<Boolean> shortNames, joins, ads, gg, white;

    void settings(Section s) {
        shortNames = s.toggle("short", "Short channel names", true).describe("Party > becomes P >, Guild > G >, Friend > F >");
        joins = s.toggle("joins", "Hide lobby joins", true).describe("Lines like \"[MVP+] Name joined the lobby!\"");
        ads = s.toggle("ads", "Hide ads", true).describe("Store links and Watchdog reports");
        gg = s.toggle("gg", "Hide gg messages", false).describe("Players saying only gg or gf");
        white = s.toggle("white", "White chat", false).describe("Chat from players without a rank in white");
    }

    void chat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        String text = e.message().trim();
        if (joins.get() && JOIN.matcher(text).matches()) {
            e.cancel();
            return;
        }
        if (ads.get() && (text.contains("store.hypixel.net") || text.contains("[WATCHDOG ANNOUNCEMENT]")
                || text.startsWith("Watchdog has banned ") || text.startsWith("Staff have banned an additional ")
                || text.equals("Blacklisted modifications are a bannable offense!"))) {
            e.cancel();
            return;
        }
        String sender = Kind.sender(text);
        if (gg.get() && sender != null) {
            String said = text.substring(text.indexOf(": ") + 2).trim().toLowerCase(Locale.ROOT);
            if (GG.matcher(said).matches()) {
                e.cancel();
                return;
            }
        }
        if (shortNames.get() && CHANNEL.matcher(e.formatted()).find()) e.edit(Cleaner::shorten);
        if (white.get() && sender != null && noRank(text)) e.edit(part -> part.replaceFirst("\u00a77: ", "\u00a77: \u00a7f"));
    }

    /** "§9Party §8>" becomes "§9P §8>". */
    private static String shorten(String part) {
        java.util.regex.Matcher m = CHANNEL.matcher(part);
        if (!m.find()) return part;
        return m.group(1) + m.group(2).charAt(0) + m.group(3) + ">" + part.substring(m.end());
    }

    /** No rank before the name: nothing, or only a Bed Wars level ("[123✫] Name: hi"), after any channel. */
    static boolean noRank(String text) {
        String t = text.replaceFirst("^(Party|P|Guild|G|Officer|O|Friend|F) > ", "");
        while (t.startsWith("[")) {
            int end = t.indexOf("] ");
            if (end < 0 || !t.substring(0, end + 1).matches("\\[\\d+.\\]")) return false;
            t = t.substring(end + 2);
        }
        return true;
    }
}
