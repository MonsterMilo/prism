package prism.builtin.visuals;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a chat message is, from its text (without colour codes): the chat tabs. */
enum Kind {
    GAME("Game"), PARTY("Party"), GUILD("Guild"), DMS("DMs");

    final String label;

    /** The kinds that get a tab (everything else is only in All). */
    static final Kind[] TABS = {PARTY, GUILD};

    Kind(String label) { this.label = label; }

    private static final Pattern DM = Pattern.compile("^(From|To) (\\[[^\\]]+\\] )?[A-Za-z0-9_]{1,16}: ");
    /** Who sent a player's message: channel, ranks and levels, the name, a guild rank, the colon. */
    private static final Pattern SENDER = Pattern.compile(
            "^(?:(?:Party|P|Guild|G|Officer|O|Friend|F) > |(?:From|To) )?(?:\\[[^\\]]*\\] )*([A-Za-z0-9_]{1,16})(?: \\[[^\\]]*\\])?: ");

    /**
     * Hypixel's own party lines, which have no "Party >": invites, joins and leaves, kicks, transfers,
     * promotions, the member list, mutes. Only these exact phrasings: a line that just says "party"
     * (a lobby ad, a game mode, another mod's notice) isn't party chat.
     */
    private static final Pattern PARTY_SYSTEM = Pattern.compile("(?i)"
            + "\\b(?:joined|left|has left|has been removed from|was removed from|have been kicked from|has disbanded|disbanded) the party\\b"
            + "|invited you to join their party"
            + "|\\binvited .+ to the party\\b"
            + "|^You (?:have joined|left) .+'s party\\b"
            + "|^You have \\d+ seconds to accept"
            + "|^The party (?:was|invite|leader|is)\\b"
            + "|\\bto Party (?:Leader|Moderator|Member)\\b"
            + "|^Party (?:Leader|Moderators?|Members?)\\b"
            + "|^You (?:are|'re) not (?:currently )?in a party"
            + "|before they are removed from the party"
            + "|^You'll be partying with"
            + "|\\bthe party chat\\b"
            + "|^You are now in the PARTY channel"
            + "|^Party is capped");

    static Kind of(String text) {
        // "Party >" is Hypixel's; "Party »" is how proxies and some mods rewrite it
        if (text.startsWith("Party > ") || text.startsWith("P > ") || text.startsWith("Party \u00bb ")) return PARTY;
        if (!SENDER.matcher(text).find() && PARTY_SYSTEM.matcher(text).find()) return PARTY;
        if (text.startsWith("Guild > ") || text.startsWith("G > ") || text.startsWith("Officer > ") || text.startsWith("O > ")
                || text.startsWith("Guild \u00bb ")) return GUILD;
        if (text.startsWith("Friend > ") || text.startsWith("F > ") || DM.matcher(text).find()) return DMS;
        return GAME;
    }

    /** The player who wrote a chat message, or null for anything else. */
    static String sender(String text) {
        Matcher m = SENDER.matcher(text);
        return m.find() ? m.group(1) : null;
    }
}
