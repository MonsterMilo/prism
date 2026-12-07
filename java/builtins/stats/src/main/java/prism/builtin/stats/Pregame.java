package prism.builtin.stats;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.PluginContext;
import prism.api.chat.Style;
import prism.api.event.ChatReceiveEvent;
import prism.api.game.LocalPlayer;
import prism.api.game.Sidebar;
import prism.api.hypixel.Location;

/**
 * Before a Bed Wars game starts Hypixel hides names in the tab list, but chat still shows them:
 * the first time someone talks, their stats go in chat. Names become accounts through Mojang's API.
 */
final class Pregame {
    /** "[123✫] [MVP+] Name: hi" (ranks and levels in brackets, then the name). */
    private static final Pattern TALK = Pattern.compile("^(?:\\[[^\\]]{1,24}\\] )*([A-Za-z0-9_]{1,16}): .+");
    private static final Stat[] SHOWN = {Stat.FKDR, Stat.WLR, Stat.WINSTREAK};

    private final StatsPlugin stats;
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    Pregame(StatsPlugin stats) { this.stats = stats; }

    void reset() { seen.clear(); }

    /** On the client thread, for every chat line. */
    void chat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR || !stats.talkOn()) return;
        Matcher m = TALK.matcher(e.message());
        if (!m.matches() || system(e)) return;
        String name = m.group(1);
        PluginContext ctx = stats.ctx();
        LocalPlayer me = ctx.game().player();
        if (me != null && (me.shownName().equalsIgnoreCase(name) || me.name().equalsIgnoreCase(name))) return;
        if (!inPregame(ctx) || !seen.add(name.toLowerCase(Locale.ROOT))) return;
        if (stats.statsFrom() == null) {
            stats.noKey();
            return;
        }
        stats.accounts().find(name).thenCompose(id -> id == null ? CompletableFuture.completedFuture((StatsPlugin.Looked) null) : stats.fetch(id))
                .whenComplete((l, t) -> {
                    if (l == null && t == null) return;   // not an account: a nick, which Nicks says
                    String text = text(name, l, t != null);
                    ctx.scheduler().runOnClientThread(() -> ctx.game().say(text));
                });
    }

    /**
     * Hypixel's own red lines ("Usage: /party chat <message>", "Error: ...") look like someone talking.
     * A red name without a rank in brackets is never a player.
     */
    static boolean system(ChatReceiveEvent e) {
        String f = e.formatted() == null ? "" : e.formatted();
        while (f.startsWith("§r")) f = f.substring(2);
        return f.startsWith("§c") && !e.message().startsWith("[");
    }

    private String text(String name, StatsPlugin.Looked l, boolean broke) {
        String shown = stats.ctx().game().name(name);
        if (broke || (l != null && l.failed && l.player == null)) return shown + Style.DASH + "couldn't get stats" + (l != null && !l.why.isEmpty() ? " (" + l.why + ")" : "");
        if (l.player == null) return shown + Style.DASH + "never played";
        boolean colour = stats.coloured();
        Bedwars b = Bedwars.from(l.player, stats.modePrefix());
        StringBuilder out = new StringBuilder().append(Stat.STARS.cell(b, colour)).append(' ').append(shown).append(" §8-");
        for (Stat s : SHOWN) {   // each label in its value's colour
            String cell = s.cell(b, colour);
            String code = cell.length() > 1 && cell.charAt(0) == '\u00a7' ? cell.substring(0, 2) : "§f";
            out.append(' ').append(code).append(s.heading).append(": ").append(cell);
        }
        return out.toString();
    }

    /** A Bed Wars game that hasn't started: the sidebar says it's waiting or counting down. */
    private static boolean inPregame(PluginContext ctx) {
        Location loc = ctx.hypixel().location();
        if (loc != null && !(loc.is("BEDWARS") && loc.inGame())) return false;
        Sidebar side = ctx.game().sidebar();
        if (side == null) return false;
        if (loc == null && !plain(side.title()).toUpperCase(Locale.ROOT).contains("BED WARS")) return false;
        for (String line : side.lines()) {
            String p = plain(line);
            if (p.contains("Waiting") || p.contains("Starting in")) return true;
        }
        return false;
    }

    private static String plain(String s) { return s.replaceAll("§.", ""); }
}
