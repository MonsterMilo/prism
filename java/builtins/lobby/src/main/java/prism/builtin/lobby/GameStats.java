package prism.builtin.lobby;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.PluginContext;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.game.LocalPlayer;
import prism.api.game.TabEntry;
import prism.api.settings.Setting;

/**
 * Game stats, a Party chat option of Pregame: counts your party's kills, finals, beds and deaths from
 * a Bed Wars game's kill and bed lines, and once the game's end summary comes ("1st Killer - ..."),
 * says them in party chat. Party members come from Hypixel's Mod API at the start line and are found
 * in tab by their UUID; a nicked member's game UUID isn't theirs, so only you are counted under a nick.
 */
final class GameStats {
    private static final String START_LINE = "Protect your bed and destroy the enemy beds.";
    private static final long LINE_GAP = 700;

    private final PluginContext ctx;
    private final Setting<Boolean> on;
    private Tally tally;
    private int game;

    GameStats(PluginContext ctx, Setting<Boolean> on) {
        this.ctx = ctx;
        this.on = on;
        ctx.events().on(ChatReceiveEvent.class, this::onChat);
        ctx.events().on(LocationEvent.class, e -> reset());
    }

    private void reset() {
        tally = null;
        game++;
    }

    private void onChat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        for (String raw : e.message().split("\n")) {
            String line = raw.trim();
            if (line.equals(START_LINE)) {
                reset();
                if (on.get()) start();
            } else if (tally != null && tally.line(line)) {
                List<String> out = tally.lines();
                tally = null;
                for (int i = 0; i < out.size(); i++) {
                    String text = "/pc " + out.get(i);
                    ctx.scheduler().later(300 + i * LINE_GAP, () -> ctx.game().sendChat(text));
                }
            }
        }
    }

    /** Asks for your party; only a game with 2 or more of it in tab is counted. */
    private void start() {
        if (ctx.game().player() == null) return;
        int at = game;
        ctx.hypixel().party().whenComplete((p, err) -> ctx.scheduler().runOnClientThread(() -> {
            if (at != game || p == null || !p.inParty()) return;
            LocalPlayer self = ctx.game().player();
            if (self == null) return;
            List<String> names = new ArrayList<>();
            names.add(self.shownName());
            for (TabEntry t : ctx.game().tabList()) {
                UUID id = t.uuid();
                if (id == null || id.equals(self.uuid()) || !p.members().containsKey(id) || t.name() == null) continue;
                if (!names.contains(t.name())) names.add(t.name());
            }
            if (names.size() >= 2) tally = new Tally(names);
        }));
    }

    /** One game's counts for the named players, from its kill and bed lines, until the end summary. */
    static final class Tally {
        private static final Pattern END_LINE = Pattern.compile("^1st Killer - .+");
        private static final Pattern FIRST = Pattern.compile("^([A-Za-z0-9_]{1,16}) .*[.!]$");
        private static final Pattern NOT_A_KILL = Pattern.compile("^\\S+ (disconnected|reconnected|was kicked|has joined|has quit|joined|left)\\b");
        private static final Pattern DEATH_WORDS = Pattern.compile("^\\S+ (was|fell|slipped|got|died|burned|tried|walked|hit the ground|didn't|withered|blew up|starved|drowned|suffocated|went|froze|stumbled)\\b");
        /** Minecraft 1.8 refuses chat messages over 100 characters. */
        static final int MAX_LINE = 100;

        private static final class Count { int kills, finals, beds, deaths; }

        /** Name in this game -> its count, in party order (you first). */
        private final Map<String, Count> party = new LinkedHashMap<>();

        Tally(List<String> names) {
            for (String n : names) party.put(n, new Count());
        }

        /** Counts a game line; true once it's the end summary. */
        boolean line(String line) {
            if (line.isEmpty()) return false;
            if (END_LINE.matcher(line).matches()) return true;
            if (line.contains(":")) return false;   // player chat has a colon; game lines don't
            if (line.startsWith("BED DESTRUCTION > ")) {
                for (Map.Entry<String, Count> c : party.entrySet()) if (mentions(line, c.getKey())) c.getValue().beds++;
                return false;
            }
            Matcher m = FIRST.matcher(line);
            if (!m.matches() || NOT_A_KILL.matcher(line).find()) return false;
            String victim = m.group(1);
            boolean fin = line.endsWith("FINAL KILL!");
            String rest = line.substring(victim.length());
            for (Map.Entry<String, Count> c : party.entrySet()) {
                Count n = c.getValue();
                if (victim.equalsIgnoreCase(c.getKey())) {
                    if (!fin && (DEATH_WORDS.matcher(line).find() || line.contains(" by "))) n.deaths++;
                } else if (mentions(rest, c.getKey())) {
                    if (fin) n.finals++;
                    else n.kills++;
                }
            }
            return false;
        }

        /** "Game stats: Milo 4K 2F 1B 3D | Ann 2K 1F 0B 4D", split over more lines when too long for /pc. */
        List<String> lines() {
            String head = "Game stats: ";
            List<String> out = new ArrayList<>();
            StringBuilder cur = new StringBuilder(head);
            for (Map.Entry<String, Count> c : party.entrySet()) {
                Count n = c.getValue();
                String part = c.getKey() + " " + n.kills + "K " + n.finals + "F " + n.beds + "B " + n.deaths + "D";
                String sep = cur.length() == head.length() ? "" : " | ";
                if ("/pc ".length() + cur.length() + sep.length() + part.length() > MAX_LINE && cur.length() > head.length()) {
                    out.add(cur.toString());
                    cur = new StringBuilder(head);
                    sep = "";
                }
                cur.append(sep).append(part);
            }
            out.add(cur.toString());
            return out;
        }

        private static boolean mentions(String line, String name) {
            int at = line.indexOf(name);
            while (at >= 0) {
                boolean start = at == 0 || !word(line.charAt(at - 1));
                int end = at + name.length();
                if (start && (end >= line.length() || !word(line.charAt(end)))) return true;
                at = line.indexOf(name, at + 1);
            }
            return false;
        }

        private static boolean word(char c) { return Character.isLetterOrDigit(c) || c == '_'; }
    }
}
