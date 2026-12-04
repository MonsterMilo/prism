package prism.builtin.helpers;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.Subscription;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.event.MouseButtonEvent;
import prism.api.event.TickEvent;
import prism.api.event.TitleEvent;
import prism.api.game.LocalPlayer;
import prism.api.game.Sidebar;
import prism.api.hypixel.Location;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * Helpers: timers and status lines for your Bed Wars game. The timers (generators and events) go
 * under the tab list's footer, and a status line (traps, upgrades, effects, teammates) goes in the
 * action bar, the way the game shows things. Everything is read from what the server shows: no
 * requests, no commands.
 */
public final class HelpersPlugin implements Plugin {
    static final String START_LINE = "Protect your bed and destroy the enemy beds.";

    private PluginContext ctx;
    private Setting<Boolean> gensOn, eventsOn, trapsOn, upgradesOn, effectsOn, teamOn;
    private AlertKind teamBig, teamKills, effectEnds;
    private final Gens gens = new Gens();
    private final Clock clock = new Clock();
    private final Base base = new Base();
    private final Team team = new Team();
    private final Effects effects = new Effects();
    private final Shop shop = new Shop();
    /** The action bar line, rebuilt on the client thread each tick. */
    private volatile String strip;
    /** The tab list footer lines last set (set again only when they change). */
    private String footer;
    private Subscription bar;
    private boolean inGame, over;
    private long slowAt;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        Section timers = ctx.settings().section("timers", "Timers").describe("At the bottom of the tab list");
        gensOn = timers.toggle("gens", "Generator timers", true).describe("Next diamond and emerald, and their tier");
        eventsOn = timers.toggle("events", "Event timers", false).describe("When beds go, sudden death and the game ends");
        Section strip = ctx.settings().section("strip", "Action bar").describe("One line above your hotbar");
        trapsOn = strip.toggle("traps", "Trap status", true).describe("Your team's traps, in order");
        upgradesOn = strip.toggle("upgrades", "Team upgrades", false).describe("What your team has bought");
        effectsOn = strip.toggle("effects", "Effect timers", true).describe("Speed, Jump Boost, Invisibility, Mining Fatigue and Magic Milk");
        teamOn = strip.toggle("team", "Team status", false).describe("Teammates respawning, out or disconnected");
        shop.settings(ctx.settings().section("shop", "Shop"));

        teamBig = ctx.alerts().kind("teamplays", "Teammate finals and beds", 0xFF55FF55, Route.CARD).tag("Teammate");
        teamKills = ctx.alerts().kind("teamkills", "Teammate kills", 0xFF55FF55).tag("Teammate");
        effectEnds = ctx.alerts().kind("effectends", "Effect running out", 0xFFFFFF55, Route.SOUND).tag("Effect").sound("note.pling", 1.5f);

        if (ctx.game().visuals() != null) bar = ctx.game().visuals().actionBar(() -> this.strip);

        ctx.events().on(ChatReceiveEvent.class, this::chat);
        ctx.events().on(TitleEvent.class, e -> {
            if (!inGame || e.kind() != TitleEvent.Kind.TITLE) return;
            String title = Gens.plain(e.text()).trim().toUpperCase(Locale.ROOT);
            if (title.equals("BED DESTROYED!")) team.bedGone();
            else if (title.startsWith("VICTORY") || title.startsWith("GAME OVER")) over = true;   // timers stop at the end
        });
        ctx.events().on(LocationEvent.class, e -> stop());
        ctx.events().on(MouseButtonEvent.class, e -> {
            if (e.button() == 1) effects.used(System.currentTimeMillis(), e.pressed());
        });
        ctx.events().on(TickEvent.class, e -> tick());
        shop.enable(ctx, this::bedwarsGame);
    }

    @Override
    public void onDisable() {
        stop();
        if (bar != null) bar.cancel();
        bar = null;
        shop.disable();
    }

    /** Your Bed Wars game (not a lobby or a replay): Hypixel's Mod API, else the sidebar. */
    private boolean bedwarsGame() {
        Location loc = ctx.hypixel().location();
        if (loc != null) return loc.is("BEDWARS") && loc.inGame();
        Sidebar side = ctx.game().sidebar();
        return side != null && !side.lobby() && Gens.plain(side.title()).toUpperCase(Locale.ROOT).contains("BED WARS");
    }

    /**
     * Whether the event times are known for this mode: Solo, Doubles, 3s and 4s. Rush, Ultimate, 4v4 and the
     * other modes have their own schedules, so only the generators (read from their holograms) show there.
     */
    private boolean measured() {
        Location loc = ctx.hypixel().location();
        if (loc == null || loc.mode() == null) return true;   // no Mod API: the usual modes are the likely ones
        String mode = loc.mode().toUpperCase(Locale.ROOT);
        return mode.equals("BEDWARS_EIGHT_ONE") || mode.equals("BEDWARS_EIGHT_TWO") || mode.equals("BEDWARS_FOUR_THREE")
                || mode.equals("BEDWARS_FOUR_FOUR");
    }

    private boolean bigTeams() {
        Location loc = ctx.hypixel().location();
        String mode = loc == null || loc.mode() == null ? "" : loc.mode().toUpperCase(Locale.ROOT);
        return mode.contains("FOUR_THREE") || mode.contains("FOUR_FOUR");
    }

    private void start() {
        long now = System.currentTimeMillis();
        inGame = true;
        over = false;
        gens.start(now, bigTeams());
        clock.start(now);
        base.start();
        team.start();
        effects.start();
    }

    private void stop() {
        inGame = false;
        over = false;
        gens.stop();
        clock.stop();
        base.stop();
        team.stop();
        effects.stop();
        strip = null;
        footer(null);
    }

    private void footer(String text) {
        if (text == null ? footer == null : text.equals(footer)) return;
        footer = text;
        ctx.tab().footer(text);
    }

    private void chat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        long now = System.currentTimeMillis();
        for (String raw : e.message().split("\n")) {
            String line = raw.trim();
            if (line.equals(START_LINE)) {
                if (bedwarsGame()) start();
                continue;
            }
            if (!inGame) continue;
            gens.chat(line, now);
            effects.chat(line);
            if (base.chat(line)) continue;
            if (line.startsWith("BED DESTRUCTION > Your Bed")) team.bedGone();
            String[] about = team.chat(line, now);
            if (about == null) continue;
            switch (about[1]) {
                case "final": teamBig.alert().player(about[0]).text("got a §cfinal kill").send(); break;
                case "bed": teamBig.alert().player(about[0]).text("broke a §cbed").send(); break;
                default: teamKills.alert().player(about[0]).text("got a kill").send(); break;
            }
        }
    }

    /** Each tick on the client thread: read the world, then what the pieces show. */
    private void tick() {
        boolean game = bedwarsGame();
        if (!game || over) {
            if (inGame) stop();
            if (game) over = true;   // stays stopped until you leave this game
            return;
        }
        long now = System.currentTimeMillis();
        if (!inGame) {   // joined a game already running (or Prism started mid-game), not the waiting lobby
            if (!started(ctx.game().sidebar())) return;
            inGame = true;
            gens.resume(bigTeams());
            base.start();
            team.start();
            effects.start();
        }
        LocalPlayer me = ctx.game().player();
        effects.tick(me, now);
        if (now - slowAt >= 1000) {   // the slower reads, once a second
            slowAt = now;
            gens.holograms(ctx.game().world() == null ? new ArrayList<>() : ctx.game().world().entities(), now);
            Sidebar side = ctx.game().sidebar();
            if (side != null) clock.sidebar(side.lines(), now);
            if (me != null) team.tab(ctx.game().tabList(), me.shownName(), now);
        }
        List<String> lines = new ArrayList<>();
        if (gensOn.get()) {
            lines.add("§b◆ §fDiamond " + Gens.roman(gens.tier(Gens.DIAMOND)) + " " + time(gens.left(Gens.DIAMOND, now))
                    + "   §2◆ §fEmerald " + Gens.roman(gens.tier(Gens.EMERALD)) + " " + time(gens.left(Gens.EMERALD, now)));
        }
        if (eventsOn.get() && measured()) {
            List<String> events = new ArrayList<>();
            for (String[] ev : clock.upcoming(now)) events.add("§7" + ev[0] + " §f" + ev[1]);
            if (!events.isEmpty()) lines.add(String.join("  §8·  ", events));
        }
        footer(lines.isEmpty() ? null : "\n" + String.join("\n", lines));   // a blank line after the server's footer
        List<String> parts = new ArrayList<>();
        if (trapsOn.get()) add(parts, "§aTraps", base.traps());
        if (upgradesOn.get()) add(parts, null, base.upgrades());
        if (effectsOn.get()) add(parts, null, effects.line(me, now, name -> effectEnds.alert().text("§f" + name + " §7runs out in §e"
                + Effects.WARN_S + "s").send()));
        if (teamOn.get()) add(parts, null, team.line(now));
        strip = parts.isEmpty() ? null : String.join(" §8| ", parts);
    }

    /** The sidebar counts down to an event ("Diamond II in 4:59") only once the game is on. */
    private static boolean started(Sidebar side) {
        if (side == null) return false;
        for (String raw : side.lines()) {
            String line = Gens.plain(raw).trim();
            if (!line.startsWith("Starting") && line.matches(".+ in \\d+:\\d\\d")) return true;
        }
        return false;
    }

    private static void add(List<String> parts, String label, String text) {
        if (text == null) return;
        String body = text.startsWith("§") ? text : "§f" + text;
        parts.add(label == null ? body : label + " " + body);
    }

    private static String time(int seconds) { return seconds < 0 ? "§8?" : "§f" + Clock.time(seconds); }
}
