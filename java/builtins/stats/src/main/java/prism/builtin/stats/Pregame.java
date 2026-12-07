package prism.builtin.stats;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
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
import prism.api.tags.TagsRequest;

/**
 * Before a Bed Wars game starts Hypixel hides names in the tab list, but chat still shows them:
 * the first time someone talks, their stats and blacklist tags go in chat. Names become accounts
 * through Mojang's API.
 */
final class Pregame {
    /** "[123✫] [MVP+] Name: hi" (ranks and levels in brackets, then the name). */
    private static final Pattern TALK = Pattern.compile("^(?:\\[[^\\]]{1,24}\\] )*([A-Za-z0-9_]{1,16}): .+");
    private static final Stat[] SHOWN = {Stat.FKDR, Stat.WLR, Stat.WINSTREAK};

    private final StatsPlugin stats;
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    Pregame(StatsPlugin stats) { this.stats = stats; }

    void reset() { seen.clear(); }

    /**
     * On the client thread, for every chat line. Everyone who talks is looked up once: their
     * blacklist tags always (so auto dodge can act on them), and the line in chat when it's on.
     */
    void chat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        Matcher m = TALK.matcher(e.message());
        if (!m.matches() || system(e)) return;
        String name = m.group(1);
        PluginContext ctx = stats.ctx();
        LocalPlayer me = ctx.game().player();
        if (me != null && (me.shownName().equalsIgnoreCase(name) || me.name().equalsIgnoreCase(name))) return;
        if (!inPregame(ctx) || !seen.add(name.toLowerCase(Locale.ROOT))) return;
        stats.accounts().find(name).whenComplete((id, t) -> ctx.scheduler().runOnClientThread(() -> talked(name, id, t != null)));
    }

    /** Client thread. {@code id} null: not an account (a nick, which Nicks says) or Mojang failed. */
    private void talked(String name, UUID id, boolean broke) {
        PluginContext ctx = stats.ctx();
        boolean line = stats.talkOn();
        if (id == null) {
            if (broke && line) ctx.game().say(ctx.game().name(name) + Style.DASH + "couldn't get stats");
            return;
        }
        TagsRequest ask = new TagsRequest(id, name);
        ctx.events().post(ask);   // Blacklist Tags looks them up now, not again when the game starts
        if (!line) return;
        boolean key = stats.statsFrom() != null;
        if (!key) stats.noKey();
        CompletableFuture<StatsPlugin.Looked> looked = key ? stats.fetch(id) : CompletableFuture.completedFuture((StatsPlugin.Looked) null);
        CompletableFuture<TagsRequest.Answer> tags = ask.taken() ? ask.answer() : CompletableFuture.completedFuture((TagsRequest.Answer) null);
        looked.handle((l, t) -> new Object[] {l, t != null}).thenCombine(tags.exceptionally(t -> null), (r, a) -> {
            StatsPlugin.Looked l = (StatsPlugin.Looked) r[0];
            boolean has = a != null && !a.shown().isEmpty();
            if (!key && !has) return null;
            String text = key ? text(name, l, (Boolean) r[1]) : stats.ctx().game().name(name);
            if (has) text += " §8- " + String.join("§7, ", a.shown());
            return new String[] {text, has ? a.hover() : null};
        }).thenAccept(out -> {
            if (out != null) ctx.scheduler().runOnClientThread(() -> ctx.game().say(out[0], out[1]));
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
        if (broke || l == null || (l.failed && l.player == null)) return shown + Style.DASH + "couldn't get stats" + (l != null && !l.why.isEmpty() ? " (" + l.why + ")" : "");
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
