package prism.builtin.lobby;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.PluginContext;
import prism.api.Scheduler;
import prism.api.chat.Button;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.event.TitleEvent;
import prism.api.game.LocalPlayer;
import prism.api.game.TabEntry;
import prism.api.hypixel.Location;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.stats.StatsRequest;

/**
 * Auto requeue, a section of Pregame: queues the next Bed Wars game for you when your bed breaks
 * (once you've respawned; never once you're out, and not after the first few minutes) and/or when
 * the game ends. In a party only the leader requeues (a member's requeue would take only them).
 * Smart stays when someone on another team is a nick or has high stats (from the Stats plugin).
 * Queues the same mode with /play, or a random map from Map Queue's list (/req list) when picked
 * and installed.
 */
final class Requeue {
    static final String SAME = "Same mode", MAP_LIST = "Map list";
    private static final String START_LINE = "Protect your bed and destroy the enemy beds.";
    private static final Pattern END_LINE = Pattern.compile("^1st Killer - .+");
    private static final Pattern FIRST = Pattern.compile("^([A-Za-z0-9_]{1,16}) .*[.!]$");
    /** Bed gone stops requeueing this far into a game (the proxy's rule). */
    private static final long CUTOFF = 3 * 60_000;
    /** Respawning takes 5 s; a little more when no RESPAWNED title comes. */
    private static final long RESPAWN_WAIT = 6_500;
    /** After the end summary, so the last lines can be read. */
    private static final long END_WAIT = 1_500;
    /** Smart: players' stats are asked for this long after the start (real names are in tab by then), and waited for at most this long. */
    private static final long SMART_PREFETCH = 3_500, SMART_WAIT = 2_500;
    static final double SMART_FKDR = 10, SMART_STARS = 1000, SMART_MONTH_FKDR = 20;

    private final PluginContext ctx;
    private final Setting<Boolean> on, bed, end, smart;
    private final Setting<String> with;

    /** One game: from its start line to the next world. */
    private static final class Game {
        final long at = System.currentTimeMillis();
        boolean done, out, notThis;
        long diedAt;
        Scheduler.Task timer;
        /** Smart: everyone seen on another team (tab drops players while they respawn). */
        final Map<String, UUID> others = new HashMap<>();
        final Map<UUID, StatsRequest.Answer> stats = new HashMap<>();
        int asked, answered;
    }

    private Game game;

    Requeue(PluginContext ctx, Section s) {
        this.ctx = ctx;
        on = s.toggle("on", "Auto requeue", false).describe("Bed Wars only. In a party, only the leader requeues");
        bed = s.toggle("bed", "When your bed breaks", true).describe("Once you respawn; not after the first 3 minutes").needs(on);
        end = s.toggle("end", "When the game ends", false).describe("After the game's summary").needs(on);
        smart = s.toggle("smart", "Smart", false)
                .describe("Stays when someone on another team is a nick, or has a 10+ FKDR, 1000+ stars or a 20+ FKDR this month").needs(on);
        with = s.choice("with", "Queue with", SAME, SAME, MAP_LIST)
                .describe("Map list: a random map from Map Queue's list (needs the Map Queue plugin)").needs(on);
        ctx.events().on(ChatReceiveEvent.class, this::onChat);
        ctx.events().on(TitleEvent.class, this::onTitle);
        ctx.events().on(LocationEvent.class, e -> reset());
        ctx.commands().register(Command.builder("autorequeue")
                .description("Auto requeue: off for this game, or on/off")
                .usage("game | on | off")
                .executes(call -> {
                    String a = call.args().isEmpty() ? "" : call.args().get(0).toLowerCase(Locale.ROOT);
                    if (a.equals("game")) {
                        Game g = game;
                        if (g == null) call.reply("Not in a Bed Wars game");
                        else {
                            g.notThis = true;
                            cancel(g);
                            call.reply("Auto requeue " + Style.BAD + "off for this game" + Style.DIM + " (back next game)");
                        }
                    } else if (a.equals("on") || a.equals("off")) {
                        on.set(a.equals("on"));
                        call.reply("Auto requeue " + (on.get() ? Style.GOOD + "on" : Style.BAD + "off"));
                    } else call.reply("Auto requeue is " + (on.get() ? Style.GOOD + "on" : Style.BAD + "off") + Style.TEXT + ". /autorequeue game | on | off");
                })
                .build());
    }

    private void reset() {
        if (game != null) cancel(game);
        game = null;
    }

    private static void cancel(Game g) {
        if (g.timer != null) g.timer.cancel();
        g.timer = null;
    }

    private void onChat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        for (String raw : e.message().split("\n")) line(raw.trim());
    }

    private void line(String line) {
        if (line.equals(START_LINE)) {
            if (!bedWars()) return;
            reset();
            Game g = game = new Game();
            if (on.get()) started(g);
            return;
        }
        Game g = game;
        if (g == null || line.isEmpty() || line.contains(":")) return;   // player chat has a colon
        String me = myName();
        if (line.startsWith("BED DESTRUCTION > Your Bed")) {
            if (bed.get()) bedGone(g);
            return;
        }
        if (END_LINE.matcher(line).matches()) {
            if (end.get() && usable(g)) {
                g.done = true;
                cancel(g);
                g.timer = ctx.scheduler().later(END_WAIT, () -> { if (game == g) go(g, "the game ended"); });
            }
            return;
        }
        Matcher m = FIRST.matcher(line);
        if (me != null && m.matches() && m.group(1).equalsIgnoreCase(me)) {
            if (line.endsWith("FINAL KILL!")) {
                g.out = true;   // spectators can't requeue from a broken bed
                if (!g.done) cancel(g);
            } else g.diedAt = System.currentTimeMillis();
        }
    }

    private void onTitle(TitleEvent e) {
        Game g = game;
        if (g == null || g.timer == null || g.done || e.kind() != TitleEvent.Kind.TITLE) return;
        if (e.text().toUpperCase(Locale.ROOT).contains("RESPAWNED")) {
            cancel(g);
            bedRequeue(g);
        }
    }

    private boolean usable(Game g) {
        return on.get() && !g.done && !g.notThis;
    }

    /** The start: a warning you can't miss, with buttons; Smart starts looking players up. */
    private void started(Game g) {
        ctx.scheduler().later(1500, () -> {
            if (game != g || !on.get()) return;
            ctx.game().say(Style.WARN + "§e§lAuto requeue is on" + (smart.get() ? " §b(Smart)" : ""),
                    Style.TEXT + "Requeues " + when() + (MAP_LIST.equals(with.get()) ? " from your map list" : ""),
                    Button.of("§e[Not this game]", "§7Stay in this game. Back on next game", "/autorequeue game"),
                    Button.of("§c[Turn off]", "§7Turn Auto requeue off", "/autorequeue off"));
        });
        if (smart.get() && bed.get()) ctx.scheduler().later(SMART_PREFETCH, () -> { if (game == g) prefetch(g); });
    }

    private String when() {
        return bed.get() && end.get() ? "when your bed breaks or the game ends" : bed.get() ? "when your bed breaks" : end.get() ? "when the game ends" : "never (pick when)";
    }

    private void bedGone(Game g) {
        if (!usable(g) || g.out || g.timer != null) return;
        if (System.currentTimeMillis() - g.at >= CUTOFF) return;
        long sinceDeath = System.currentTimeMillis() - g.diedAt;
        if (sinceDeath < RESPAWN_WAIT) {   // waiting to respawn: once the RESPAWNED title comes
            ctx.game().say(Style.BAD + "Bed gone" + Style.SEP + "requeueing once you respawn");
            g.timer = ctx.scheduler().later(RESPAWN_WAIT - sinceDeath, () -> { if (game == g) { g.timer = null; bedRequeue(g); } });
            return;
        }
        bedRequeue(g);
    }

    private void bedRequeue(Game g) {
        if (!usable(g) || g.out) return;
        g.done = true;
        if (!smart.get()) {
            go(g, "your bed broke");
            return;
        }
        String why = nickHere(g);
        if (why != null) {
            stay(why);
            return;
        }
        prefetch(g);
        long until = System.currentTimeMillis() + SMART_WAIT;
        waitStats(g, until);
    }

    private void waitStats(Game g, long until) {
        if (game != g) return;
        if (g.answered < g.asked && System.currentTimeMillis() < until) {
            g.timer = ctx.scheduler().later(200, () -> waitStats(g, until));
            return;
        }
        g.timer = null;
        String why = strongHere(g);
        if (why != null) stay(why);
        else go(g, "your bed broke");
    }

    private void stay(String why) {
        ctx.game().say(Style.BAD + "Bed gone" + Style.SEP + "§bstaying" + Style.TEXT + ": " + why);
    }

    /** Everyone on another team in tab now (kept for the game). */
    private void others(Game g) {
        char mine = myTeam();
        String me = myName();
        for (TabEntry t : ctx.game().tabList()) {
            if (t.uuid() == null || t.name() == null || t.name().equalsIgnoreCase(me)) continue;
            if (t.uuid().version() == 2) continue;   // pregame's scrambled names, Hypixel's NPCs
            char c = t.team() == null ? 0 : t.team().color();
            if (mine != 0 && c == mine) continue;
            g.others.put(t.name(), t.uuid());
        }
    }

    private String nickHere(Game g) {
        others(g);
        for (Map.Entry<String, UUID> e : g.others.entrySet())
            if (e.getValue().version() == 1) return Style.VALUE + e.getKey() + Style.TEXT + " is a nick";
        return null;
    }

    private void prefetch(Game g) {
        others(g);
        for (Map.Entry<String, UUID> e : g.others.entrySet()) {
            UUID id = e.getValue();
            if (id.version() != 4 || g.stats.containsKey(id)) continue;
            StatsRequest r = new StatsRequest(id, e.getKey());
            ctx.events().post(r);
            if (!r.taken()) return;   // Stats is off: nothing to wait for
            g.asked++;
            g.stats.put(id, null);
            r.answer().thenAccept(a -> ctx.scheduler().runOnClientThread(() -> {
                if (game != g) return;
                g.stats.put(id, a);
                g.answered++;
            }));
        }
    }

    private String strongHere(Game g) {
        for (Map.Entry<String, UUID> e : g.others.entrySet()) {
            StatsRequest.Answer a = g.stats.get(e.getValue());
            String why = strong(e.getKey(), a);
            if (why != null) return why;
        }
        return null;
    }

    /** Why this player keeps Smart in the game, or null. */
    static String strong(String name, StatsRequest.Answer a) {
        if (a == null) return null;
        String who = Style.VALUE + name + Style.TEXT;
        if (a.fkdr() >= SMART_FKDR) return who + " has a " + Style.VALUE + String.format(Locale.ROOT, "%.1f", a.fkdr()) + Style.TEXT + " FKDR";
        if (a.stars() >= SMART_STARS) return who + " is " + Style.VALUE + (long) a.stars() + "✫";
        if (a.monthFkdr() >= SMART_MONTH_FKDR) return who + " has a " + Style.VALUE + String.format(Locale.ROOT, "%.1f", a.monthFkdr()) + Style.TEXT + " FKDR this month";
        return null;
    }

    /** Requeues, if you lead your party (or aren't in one). */
    private void go(Game g, String why) {
        if (game != g || !on.get() || g.notThis) return;
        Location loc = ctx.hypixel().location();
        String mode = loc == null ? null : loc.mode();
        if (mode == null) return;
        UUID me = ctx.game().player() == null ? null : ctx.game().player().uuid();
        ctx.hypixel().party().whenComplete((p, err) -> ctx.scheduler().runOnClientThread(() -> {
            if (game != g) return;
            if (p != null && p.inParty() && p.leader() != null && !p.leader().equals(me)) {
                ctx.game().say(Style.DIM + "Auto requeue: only your party leader requeues");
                return;
            }
            if (MAP_LIST.equals(with.get()) && queueMapList(ctx, mode, null)) {
                ctx.game().say(Style.TEXT + "Requeueing from your map list" + Style.DIM + " (" + why + ")");
                return;
            }
            ctx.game().say(Style.TEXT + "Requeueing" + Style.DIM + " (" + why + ")");
            ctx.game().sendChat("/play " + mode.toLowerCase(Locale.ROOT));
        }));
    }

    /**
     * Runs Map Queue's "/req <mode> list" for a Bed Wars location mode, leaving out {@code skip} (the
     * map you're dodging; null for none) unless it's the only one; false when it can't (not installed, other mode).
     */
    static boolean queueMapList(PluginContext ctx, String locationMode, String skip) {
        String word = reqMode(locationMode);
        String not = skip == null || skip.trim().isEmpty() ? "" : " not " + skip.trim();
        return word != null && ctx.commands().run("/req " + word + " list" + not);
    }

    /** Map Queue's word for a Bed Wars mode ("BEDWARS_EIGHT_TWO" -> "doubles"), null for others (Dreams...). */
    static String reqMode(String locationMode) {
        if (locationMode == null) return null;
        switch (locationMode.toUpperCase(Locale.ROOT)) {
            case "BEDWARS_EIGHT_ONE": return "solo";
            case "BEDWARS_EIGHT_TWO": return "doubles";
            case "BEDWARS_FOUR_THREE": return "3v3v3v3";
            case "BEDWARS_FOUR_FOUR": return "4v4v4v4";
            case "BEDWARS_TWO_FOUR": return "4v4";
            default: return null;
        }
    }

    private boolean bedWars() {
        Location loc = ctx.hypixel().location();
        return loc == null || loc.is("BEDWARS");
    }

    private String myName() {
        LocalPlayer p = ctx.game().player();
        return p == null ? null : p.shownName();
    }

    private char myTeam() {
        String me = myName();
        if (me == null) return 0;
        for (TabEntry t : ctx.game().tabList())
            if (me.equalsIgnoreCase(t.name())) return t.team() == null ? 0 : t.team().color();
        return 0;
    }
}
