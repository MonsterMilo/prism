package prism.builtin.visuals;

/** Which chat tab lines land in, on Hypixel and on servers or proxies that word things differently (run by {@code gradle check}). */
public final class SelfTest {
    private SelfTest() {}

    private static int failed;

    private static void is(Kind want, String text) {
        Kind got = Kind.of(text);
        if (got != want) {
            failed++;
            System.err.println("FAIL '" + text + "': want " + want + ", got " + got);
        }
    }

    private static void line(boolean hidden, String plain, boolean ads, boolean stats, java.util.List<String> words, String ad) {
        if (VisualsPlugin.hiddenLine(plain, ads, stats, words, ad) != hidden) fail("tab line '" + plain + "' hidden should be " + hidden);
    }

    private static void fail(String what) {
        failed++;
        System.err.println("FAIL " + what);
    }

    private static void lobby(boolean want, prism.api.hypixel.Location loc) {
        if (VisualsPlugin.mainLobby(loc) != want) {
            failed++;
            System.err.println("FAIL main lobby " + loc + ": want " + want);
        }
    }

    public static void main(String[] args) {
        // Hypixel party chat and party notices
        is(Kind.PARTY, "Party > [MVP+] Bob: party hello");
        is(Kind.PARTY, "P > [MVP+] Bob: party hello");
        is(Kind.PARTY, "[MVP+] Bob has invited you to join their party!");
        is(Kind.PARTY, "[VIP] Steve invited [MVP+] Bob to the party! They have 60 seconds to accept.");
        is(Kind.PARTY, "You have 60 seconds to accept. Click here to join!");
        is(Kind.PARTY, "[MVP+] Bob joined the party.");
        is(Kind.PARTY, "You have joined [MVP+] Bob's party!");
        is(Kind.PARTY, "[MVP+] Bob has left the party.");
        is(Kind.PARTY, "You left the party.");
        is(Kind.PARTY, "[MVP+] Bob has been removed from the party.");
        is(Kind.PARTY, "You have been kicked from the party by [MVP+] Bob");
        is(Kind.PARTY, "[MVP+] Bob has disbanded the party!");
        is(Kind.PARTY, "The party was disbanded because all invites expired and the party was empty.");
        is(Kind.PARTY, "The party invite to Bob has expired");
        is(Kind.PARTY, "The party was transferred to [MVP+] Bob by [VIP] Steve");
        is(Kind.PARTY, "[MVP+] Bob has promoted [VIP] Steve to Party Moderator");
        is(Kind.PARTY, "Party Members (3)");
        is(Kind.PARTY, "Party Leader: [MVP+] Bob ●");
        is(Kind.PARTY, "Party Members: [VIP] Steve ● Alice ●");
        is(Kind.PARTY, "You are not currently in a party.");
        is(Kind.PARTY, "[MVP+] Bob has disconnected, they have 5 minutes to rejoin before they are removed from the party.");
        is(Kind.PARTY, "You'll be partying with: [MVP+] Bob, [VIP] Steve");
        is(Kind.PARTY, "[MVP+] Bob has muted the party chat.");
        // other servers and proxies: "Party »"
        is(Kind.PARTY, "Party » ToenailTim222ng: bye");
        is(Kind.PARTY, "Party » [❄] aoso: snow u are special");
        is(Kind.PARTY, "Party » You left aoso's party.");
        is(Kind.PARTY, "Party » ✔ ToenailTim222ng joined the party.");
        is(Kind.PARTY, "You left aoso's party.");
        // lines that only mention a party aren't party chat
        is(Kind.GAME, "Session » Party of 2 joined (3/16) - 1 nick");
        is(Kind.GAME, "• Mode: Block Fight Party");
        is(Kind.GAME, "* AbeLuvsLex: JOIN PARTY FOR BIG GAMES /p join AbeLuvsLex");
        is(Kind.GAME, "[MVP+] Alice: anyone want to party?");
        is(Kind.GAME, "[MVP+] Alice: Bob joined the party lol");
        is(Kind.GAME, "Party Games is now open!");
        is(Kind.GAME, "[MVP+] Steve joined the lobby!");
        // the other tabs
        is(Kind.GUILD, "Guild > [MVP+] Pal [Member]: guild hi");
        is(Kind.GUILD, "G > Pal: guild hi");
        is(Kind.GUILD, "Guild » Pal: guild hi");
        is(Kind.DMS, "From [MVP+] Bob: hey");
        is(Kind.DMS, "To Bob: hey");
        is(Kind.DMS, "Friend > Bob joined.");
        is(Kind.GAME, "[MVP+] Alice: hello all");

        // Mute lobby sounds: main lobbies only
        lobby(true, new prism.api.hypixel.Location("lobby3", "BEDWARS", "lobby3", "LOBBY", null));
        lobby(true, new prism.api.hypixel.Location("lobby1", "MAIN", "lobby1", null, null));
        lobby(false, new prism.api.hypixel.Location("mini1A", "BEDWARS", null, "BEDWARS_EIGHT_ONE", "Lighthouse"));
        lobby(false, new prism.api.hypixel.Location("limbo", null, null, null, null));
        lobby(false, null);

        // Tab list lines: ads, the game stats line, and the player's own words
        java.util.List<String> none = VisualsPlugin.words(""), words = VisualsPlugin.words(" Lobby , ,TIP");
        line(true, "Ranks, Boosters & MORE! STORE.HYPIXEL.NET", true, false, none, "store.hypixel.net");
        line(false, "Ranks, Boosters & MORE! STORE.HYPIXEL.NET", false, false, none, "store.hypixel.net");
        line(true, "You are playing on MC.HYPIXEL.NET", true, false, none, "mc.hypixel.net");
        line(true, "Kills: 3 Final Kills: 1 Beds Broken: 0", false, true, none, "store.hypixel.net");
        line(false, "Kills: 3 Final Kills: 1 Beds Broken: 0", true, false, none, "store.hypixel.net");
        line(true, "Bed Wars Lobby #3", false, false, words, "store.hypixel.net");
        line(true, "Tip: try /req", false, false, words, "store.hypixel.net");
        line(false, "Bed Wars", false, false, words, "store.hypixel.net");
        if (words.size() != 2) fail("words: " + words);
        // real lines from 508 recordings (12-14): other modes' "Kills: 3" counts as game stats; the nick line never does
        line(true, "Kills: 3", false, true, none, "store.hypixel.net");
        line(false, "You are currently NICKED (in games only)", true, true, none, "store.hypixel.net");
        line(false, "You are playing on MC.HYPIXEL.NET", false, true, none, "mc.hypixel.net");
        if (failed > 0) {
            System.err.println(failed + " failed");
            System.exit(1);
        }
        System.out.println("visuals self test ok");
    }
}
