package prism.builtin.helpers;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.event.MouseButtonEvent;
import prism.api.event.TickEvent;
import prism.api.event.TitleEvent;
import prism.api.game.LocalPlayer;
import prism.api.game.Sidebar;
import prism.api.hud.Anchor;
import prism.api.hud.Canvas;
import prism.api.hud.HudPiece;
import prism.api.hud.Palette;
import prism.api.hypixel.Location;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * Helpers: timers and status lines for your Bed Wars game. A "Game timers" piece (generators and
 * events) and a "Status strip" above the hotbar (traps, upgrades, effects, teammates), both placed
 * in the HUD editor. Everything is read from what the server shows: no requests, no commands.
 */
public final class HelpersPlugin implements Plugin {
    static final String START_LINE = "Protect your bed and destroy the enemy beds.";
    private static final float SIZE = 7, PAD = 4, GAP = 2;

    private PluginContext ctx;
    private Setting<Boolean> gensOn, eventsOn, trapsOn, upgradesOn, effectsOn, teamOn;
    private AlertKind teamBig, teamKills, effectEnds;
    private final Gens gens = new Gens();
    private final Clock clock = new Clock();
    private final Base base = new Base();
    private final Team team = new Team();
    private final Effects effects = new Effects();
    private final Shop shop = new Shop();
    /** What the pieces show, rebuilt on the client thread each tick (drawing only reads these). */
    private volatile List<String[]> timerRows = new ArrayList<>();
    private volatile String strip;
    private boolean inGame, over;
    private long slowAt;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        Section timers = ctx.settings().section("timers", "Timers").describe("The Game timers piece (move it with Edit HUD)");
        gensOn = timers.toggle("gens", "Generator timers", true).describe("Next diamond and emerald, and their tier");
        eventsOn = timers.toggle("events", "Event timers", true).describe("When beds go, sudden death and the game ends");
        Section strip = ctx.settings().section("strip", "Status strip").describe("One line above your hotbar (move it with Edit HUD)");
        trapsOn = strip.toggle("traps", "Trap status", true).describe("Your team's traps, in order");
        upgradesOn = strip.toggle("upgrades", "Team upgrades", true).describe("What your team has bought");
        effectsOn = strip.toggle("effects", "Effect timers", true).describe("Speed, Jump Boost, Invisibility, Mining Fatigue and Magic Milk");
        teamOn = strip.toggle("team", "Team status", true).describe("Teammates respawning, out or disconnected");
        shop.settings(ctx.settings().section("shop", "Shop"));

        teamBig = ctx.alerts().kind("teamplays", "Teammate finals and beds", 0xFF55FF55, Route.CARD).tag("Teammate");
        teamKills = ctx.alerts().kind("teamkills", "Teammate kills", 0xFF55FF55).tag("Teammate");
        effectEnds = ctx.alerts().kind("effectends", "Effect running out", 0xFFFFFF55, Route.SOUND).tag("Effect").sound("note.pling", 1.5f);

        ctx.hud().add("timers", "Game timers", Anchor.TOP_LEFT, 4, 40, new HudPiece() {
            @Override public float width(Canvas c, boolean example) { return timersWidth(c, example); }
            @Override public float height(Canvas c, boolean example) { return timersHeight(c, example); }
            @Override public void draw(Canvas c, boolean example) { drawTimers(c, example); }
        });
        ctx.hud().add("strip", "Status strip", Anchor.BOTTOM, 0, 52, new HudPiece() {
            @Override public float width(Canvas c, boolean example) { return stripWidth(c, example); }
            @Override public float height(Canvas c, boolean example) { return stripWidth(c, example) <= 0 ? 0 : c.lineHeight(SIZE) + PAD * 2; }
            @Override public void draw(Canvas c, boolean example) { drawStrip(c, example); }
        });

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
        shop.disable();
    }

    /** Your Bed Wars game (not a lobby or a replay): Hypixel's Mod API, else the sidebar. */
    private boolean bedwarsGame() {
        Location loc = ctx.hypixel().location();
        if (loc != null) return loc.is("BEDWARS") && loc.inGame();
        Sidebar side = ctx.game().sidebar();
        return side != null && Gens.plain(side.title()).toUpperCase(Locale.ROOT).contains("BED WARS");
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
        timerRows = new ArrayList<>();
        strip = null;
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
        List<String[]> rows = new ArrayList<>();
        if (gensOn.get()) {
            rows.add(new String[] {"§b◆ §fDiamond " + Gens.roman(gens.tier(Gens.DIAMOND)), time(gens.left(Gens.DIAMOND, now))});
            rows.add(new String[] {"§2◆ §fEmerald " + Gens.roman(gens.tier(Gens.EMERALD)), time(gens.left(Gens.EMERALD, now))});
        }
        if (eventsOn.get() && measured()) for (String[] ev : clock.upcoming(now)) rows.add(new String[] {"§7" + ev[0], "§f" + ev[1]});
        timerRows = rows;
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

    // ------------------------------------------------------------------ drawing

    private static final List<String[]> EXAMPLE_ROWS = new ArrayList<>();
    private static final String EXAMPLE_STRIP = "§aTraps §fBlindness §8› §fReveal §8| §fSharp §8· §fProt II §8| §bSpeed §f23s §8· §fMilk 18s";

    static {
        EXAMPLE_ROWS.add(new String[] {"§b◆ §fDiamond II", "§f0:14"});
        EXAMPLE_ROWS.add(new String[] {"§2◆ §fEmerald I", "§f0:41"});
        EXAMPLE_ROWS.add(new String[] {"§7Beds gone", "§f12:31"});
        EXAMPLE_ROWS.add(new String[] {"§7Sudden death", "§f22:31"});
        EXAMPLE_ROWS.add(new String[] {"§7Game end", "§f32:31"});
    }

    private List<String[]> rows(boolean example) {
        List<String[]> rows = timerRows;
        return rows.isEmpty() && example ? EXAMPLE_ROWS : rows;
    }

    private float timersWidth(Canvas c, boolean example) {
        List<String[]> rows = rows(example);
        if (rows.isEmpty()) return 0;
        float left = 0, right = 0;
        for (String[] r : rows) {
            left = Math.max(left, c.textWidth(r[0], SIZE, false));
            right = Math.max(right, c.textWidth(r[1], SIZE, false));
        }
        return PAD * 2 + left + 8 + right;
    }

    private float timersHeight(Canvas c, boolean example) {
        List<String[]> rows = rows(example);
        if (rows.isEmpty()) return 0;
        return PAD * 2 + rows.size() * c.lineHeight(SIZE) + (rows.size() - 1) * GAP;
    }

    private void drawTimers(Canvas c, boolean example) {
        List<String[]> rows = rows(example);
        if (rows.isEmpty()) return;
        Palette p = c.palette();
        float w = timersWidth(c, example), h = timersHeight(c, example), line = c.lineHeight(SIZE);
        c.shadow(0, 0, w, h, 5, 6, p.shadow());
        c.round(0, 0, w, h, 5, p.card());
        float y = PAD;
        for (String[] r : rows) {
            c.text(r[0], PAD, y, SIZE, p.text(), false);
            c.text(r[1], w - PAD - c.textWidth(r[1], SIZE, false), y, SIZE, p.text(), false);
            y += line + GAP;
        }
    }

    private String stripText(boolean example) {
        String s = strip;
        return s == null && example ? EXAMPLE_STRIP : s;
    }

    private float stripWidth(Canvas c, boolean example) {
        String s = stripText(example);
        return s == null ? 0 : PAD * 2 + c.textWidth(s, SIZE, false);
    }

    private void drawStrip(Canvas c, boolean example) {
        String s = stripText(example);
        if (s == null) return;
        Palette p = c.palette();
        float w = stripWidth(c, example), h = c.lineHeight(SIZE) + PAD * 2;
        c.shadow(0, 0, w, h, 5, 6, p.shadow());
        c.round(0, 0, w, h, 5, p.card());
        c.text(s, PAD, PAD, SIZE, p.text(), false);
    }
}
