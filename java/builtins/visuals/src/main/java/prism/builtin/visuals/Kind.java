package prism.builtin.visuals;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a chat message is, from its text (without colour codes): the chat tabs. */
enum Kind {
    GAME("Game"), PARTY("Party"), GUILD("Guild"), DMS("DMs");

    final String label;

    Kind(String label) { this.label = label; }

    private static final Pattern DM = Pattern.compile("^(From|To) (\\[[^\\]]+\\] )?[A-Za-z0-9_]{1,16}: ");
    /** Who sent a player's message: channel, ranks and levels, the name, a guild rank, the colon. */
    private static final Pattern SENDER = Pattern.compile(
            "^(?:(?:Party|P|Guild|G|Officer|O|Friend|F) > |(?:From|To) )?(?:\\[[^\\]]*\\] )*([A-Za-z0-9_]{1,16})(?: \\[[^\\]]*\\])?: ");

    /** Hypixel's own party lines (invites, joins, leaves, the member list), which have no "Party >". */
    private static final Pattern PARTY_SYSTEM = Pattern.compile("(?i)\\bparty\\b");

    static Kind of(String text) {
        if (text.startsWith("Party > ") || text.startsWith("P > ")) return PARTY;
        if (PARTY_SYSTEM.matcher(text).find() && !SENDER.matcher(text).find()) return PARTY;
        if (text.startsWith("Guild > ") || text.startsWith("G > ") || text.startsWith("Officer > ") || text.startsWith("O > ")) return GUILD;
        if (text.startsWith("Friend > ") || text.startsWith("F > ") || DM.matcher(text).find()) return DMS;
        return GAME;
    }

    /** The player who wrote a chat message, or null for anything else. */
    static String sender(String text) {
        Matcher m = SENDER.matcher(text);
        return m.find() ? m.group(1) : null;
    }
}
