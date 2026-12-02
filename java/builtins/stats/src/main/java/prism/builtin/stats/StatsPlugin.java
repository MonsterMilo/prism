package prism.builtin.stats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.game.Sidebar;
import prism.api.game.TabEntry;
import prism.api.hypixel.Location;
import prism.api.json.Json;
import prism.api.nametag.NametagLine;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.source.Reply;
import prism.api.source.Source;
import prism.api.tab.TabColumn;

/**
 * Stats: Bed Wars stats in the tab list, from the player's own Hypixel key. Looks up everyone in
 * the tab list once (kept for 10 minutes), a few at a time, and keeps to Hypixel's rate limit
 * through Prism's shared Hypixel source.
 */
public final class StatsPlugin implements Plugin {
    private static final long FRESH_MS = 10 * 60_000, RETRY_MS = 2 * 60_000;
    private static final int AT_ONCE = 3, COLUMNS = 6, TAG_STATS = 3;
    private static final String WAIT = "§8…", NONE = "§8-";
    static final String[] MODES = {"This mode", "Overall"};

    private PluginContext ctx;
    private Source hypixel;
    private Setting<Boolean> show, colours, tags, talk;
    private Setting<String> mode, sort;
    private Setting<List<String>> picks, tagPicks, duelPicks, duelTagPicks;
    /** The game the columns are for: "bedwars", "duels" or null (none). */
    private volatile String game;
    private NametagLine tagLine;
    private final Pregame pregame = new Pregame(this);
    private Accounts accounts;
    private final List<TabColumn> columns = new ArrayList<>();
    private final List<Stat> shown = new ArrayList<>();
    private final List<DuelStat> shownDuels = new ArrayList<>();
    private final Map<UUID, Looked> looked = new ConcurrentHashMap<>();
    /** Everyone in tab with stats, for the current mode (rebuilt every refresh; the sort reads it). */
    private volatile Map<UUID, Bedwars> current = new ConcurrentHashMap<>();
    private final AtomicInteger asking = new AtomicInteger();
    private volatile boolean active, toldNoKey, stopped;

    /** A player's reply from Hypixel: their player object, or null when Hypixel has no such player. */
    static final class Looked {
        final Object player;
        final long at;
        final boolean pending, failed;

        Looked(Object player, long at, boolean pending, boolean failed) {
            this.player = player;
            this.at = at;
            this.pending = pending;
            this.failed = failed;
        }
    }

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        hypixel = ctx.sources().hypixel();
        Section gen = ctx.settings().section("general", "General");
        mode = gen.choice("mode", "Stats for", MODES[0], MODES).describe("Your game's mode, or all modes");
        colours = gen.toggle("colours", "Colours", true).describe("Prestige colours, and colour steps for each stat");
        Section tab = ctx.settings().section("tab", "Tab list").describe("Stat columns in the tab list");
        show = tab.toggle("show", "Stats in tab", true).describe("Adds stat columns to the tab list");
        picks = tab.picks("columns", "Bed Wars columns", COLUMNS, labels(Stat.STARS, Stat.FKDR, Stat.WLR, Stat.FINALS, Stat.WINS), Stat.pickable())
                .describe("Bed Wars: up to " + COLUMNS + ", left to right in the order you click them");
        duelPicks = tab.picks("duels", "Duels columns", COLUMNS,
                duelLabels(DuelStat.TITLE, DuelStat.WLR, DuelStat.WINS, DuelStat.WINSTREAK), DuelStat.labels());
        sort = tab.choice("sort", "Sort teams by", Stat.INDEX.label, Stat.labels()).describe("Stronger players first in each team");
        Section above = ctx.settings().section("nametags", "Name tags").describe("A line of stats above players' names");
        tags = above.toggle("show", "Stats above names", true);
        tagPicks = above.picks("stats", "Bed Wars stats", TAG_STATS, labels(Stat.STARS, Stat.FKDR), Stat.pickable())
                .describe("Up to " + TAG_STATS + ", in the order you click them");
        duelTagPicks = above.picks("duels", "Duels stats", TAG_STATS, duelLabels(DuelStat.TITLE, DuelStat.WLR), DuelStat.labels());
        Section pre = ctx.settings().section("pregame", "Pregame").describe("Before the game starts, when names are hidden");
        talk = pre.toggle("talk", "Stats when players talk", true).describe("A line in chat with their stats, once each");
        tagLine = ctx.nametags().line("stats");
        accounts = new Accounts(ctx);
        new Lookup(this);
        SessionWindow.register(ctx, new Session(this));

        picks.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        duelPicks.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        colours.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        mode.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        show.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        tags.onChange(v -> tagLine.clear());
        sort.onChange(v -> applySort());
        ctx.events().on(LocationEvent.class, e -> {
            clearCells();
            pregame.reset();
            rebuild();   // Bed Wars and Duels have their own columns
        });
        ctx.events().on(ChatReceiveEvent.class, pregame::chat);
        ctx.scheduler().runOnClientThread(this::rebuild);   // reads the game, so on its thread
        applySort();
        ctx.scheduler().every(1000, this::refresh);
    }

    @Override
    public void onDisable() {
        stopped = true;   // Prism removes the columns and the sort itself
        columns.clear();
        looked.clear();
    }

    /** The columns as the settings pick them for the game you're in (all removed and added again, in order). */
    private void rebuild() {
        if (stopped) return;
        for (TabColumn c : columns) c.remove();
        columns.clear();
        shown.clear();
        shownDuels.clear();
        game = game();
        if (!show.get() || game == null) return;
        if (game.equals("duels")) {
            for (String label : duelPicks.get()) {
                DuelStat stat = DuelStat.byLabel(label);
                if (stat == null || shownDuels.contains(stat)) continue;
                shownDuels.add(stat);
                columns.add(ctx.tab().column("duels_" + stat.name().toLowerCase(Locale.ROOT), stat.heading));
            }
        } else {
            for (String label : picks.get()) {
                Stat stat = Stat.byLabel(label);
                if (stat == Stat.NONE || shown.contains(stat)) continue;
                shown.add(stat);
                columns.add(ctx.tab().column(stat.name().toLowerCase(Locale.ROOT), stat.heading));
            }
        }
        refresh();
    }

    private void applySort() {
        Stat by = Stat.byLabel(sort.get());
        if (by == Stat.NONE) {
            ctx.tab().sortBy(null);
            return;
        }
        ctx.tab().sortBy(id -> {
            if (!active || !show.get() || !"bedwars".equals(game)) return Double.NaN;
            Bedwars b = stats(id);
            return b == null ? Double.NaN : by.value(b);
        });
    }

    private void clearCells() {
        for (TabColumn c : columns) c.clear();
        tagLine.clear();
    }

    /** Once a second on the client thread: who's in tab, what to ask Hypixel, what each cell and name tag shows. */
    private void refresh() {
        String now = game();
        if (!java.util.Objects.equals(now, game)) {   // went in or out of a game the columns aren't for
            rebuild();
            return;
        }
        boolean tab = show.get() && !columns.isEmpty(), above = tags.get();
        boolean on = now != null && (tab || above);
        if (on && !hypixel.hasKey()) {   // nothing to show without the player's key
            noKey();
            on = false;
        }
        if (on != active) {
            active = on;
            if (!on) clearCells();
        }
        if (!on) return;
        boolean duels = now.equals("duels");
        long time = System.currentTimeMillis();
        String prefix = prefix();
        boolean colour = colours.get();
        Map<UUID, Bedwars> next = new ConcurrentHashMap<>();
        for (TabEntry e : ctx.game().tabList()) {
            UUID id = e.uuid();
            if (id == null || id.version() != 4) continue;   // Hypixel's NPCs and nicks aren't real accounts
            Looked l = lookUp(id, time);
            boolean known = l != null && l.player != null;
            Bedwars b = known && !duels ? Bedwars.from(l.player, prefix) : null;
            Duels d = known && duels ? Duels.from(l.player, prefix) : null;
            if (b != null) next.put(id, b);
            if (tab) {
                for (int c = 0; c < columns.size(); c++) {
                    String text = b != null ? shown.get(c).cell(b, colour) : d != null ? shownDuels.get(c).cell(d, colour)
                            : l == null || l.pending ? WAIT : NONE;
                    columns.get(c).set(id, text);
                }
            }
            String line = !above ? null : b != null ? line(b, tagPicks.get(), colour) : d != null ? duelLine(d, colour) : null;
            tagLine.set(id, line);
        }
        current = next;
    }

    /** Duels stats for a name tag, each with its heading except the title. */
    private String duelLine(Duels d, boolean colour) {
        StringBuilder out = new StringBuilder();
        for (String p : duelTagPicks.get()) {
            DuelStat s = DuelStat.byLabel(p);
            if (s == null) continue;
            if (out.length() > 0) out.append(' ');
            if (s != DuelStat.TITLE) out.append("§7").append(s.heading).append(' ');
            out.append(s.cell(d, colour));
        }
        return out.toString();
    }

    /** The stats a line shows (name tags, chat), each with its heading except stars. */
    String line(Bedwars b, List<String> picked, boolean colour) {
        StringBuilder out = new StringBuilder();
        for (String p : picked) {
            Stat s = Stat.byLabel(p);
            if (s == Stat.NONE) continue;
            if (out.length() > 0) out.append(' ');
            if (s != Stat.STARS) out.append("§7").append(s.heading).append(' ');
            out.append(s.cell(b, colour));
        }
        return out.toString();
    }

    /** One hint per session, in chat. */
    void noKey() {
        if (toldNoKey) return;
        toldNoKey = true;
        ctx.game().chat("§7[Stats] Add your Hypixel key in the Prism menu > Sources and keys to see stats.");
    }

    /** What Hypixel said about a player, asking again when it's old (or never asked). */
    Looked lookUp(UUID id, long time) {
        Looked l = looked.get(id);
        if (l == null || (!l.pending && time - l.at > (l.failed ? RETRY_MS : FRESH_MS))) ask(id, time);
        return looked.get(id);
    }

    private Bedwars stats(UUID id) {
        return current.get(id);
    }

    private String prefix() {
        if (!MODES[0].equals(mode.get())) return "";
        Location loc = ctx.hypixel().location();
        if (loc == null) return "";
        return loc.is("DUELS") ? Duels.prefix(loc.mode()) : Bedwars.prefix(loc.mode());
    }

    private static List<String> duelLabels(DuelStat... stats) {
        List<String> out = new ArrayList<>();
        for (DuelStat s : stats) out.add(s.label);
        return out;
    }

    private static List<String> labels(Stat... stats) {
        List<String> out = new ArrayList<>();
        for (Stat s : stats) out.add(s.label);
        return out;
    }

    PluginContext ctx() { return ctx; }

    Source hypixel() { return hypixel; }

    Accounts accounts() { return accounts; }

    boolean coloured() { return colours.get(); }

    boolean talkOn() { return talk.get(); }

    String modePrefix() { return prefix(); }

    /** A player's stats for chat: the saved answer while fresh, else Hypixel's (not limited like the tab's). */
    java.util.concurrent.CompletableFuture<Looked> fetch(UUID id) {
        Looked l = looked.get(id);
        if (l != null && !l.pending && !l.failed && System.currentTimeMillis() - l.at < FRESH_MS)
            return java.util.concurrent.CompletableFuture.completedFuture(l);
        return hypixel.get("/v2/player?uuid=" + id.toString().replace("-", "")).thenApply(r -> {
            Looked n = read(r, l);
            looked.put(id, n);
            return n;
        });
    }

    private void ask(UUID id, long time) {
        if (asking.get() >= AT_ONCE) return;
        Looked before = looked.get(id);
        looked.put(id, new Looked(before == null ? null : before.player, time, true, false));
        asking.incrementAndGet();
        hypixel.get("/v2/player?uuid=" + id.toString().replace("-", "")).whenComplete((r, t) -> {
            asking.decrementAndGet();
            looked.put(id, read(r, before));
        });
    }

    private Looked read(Reply r, Looked before) {
        long now = System.currentTimeMillis();
        Object old = before == null ? null : before.player;
        if (r == null || !r.ok()) {
            if (r != null && r.status() != 0) ctx.log().warn("Hypixel answered " + r.status() + " for a player");
            return new Looked(old, now, false, true);
        }
        try {
            Object body = Json.parse(r.body());
            Object player = Json.at(body, "player");
            return new Looked(player instanceof Map ? player : null, now, false, false);
        } catch (RuntimeException e) {
            ctx.log().warn("bad reply from Hypixel: " + e.getMessage());
            return new Looked(old, now, false, true);
        }
    }

    /** The game you're playing ("bedwars" or "duels"; not a lobby), from Hypixel's Mod API or else the scoreboard. */
    String game() {
        Location loc = ctx.hypixel().location();
        if (loc != null) return !loc.inGame() ? null : loc.is("BEDWARS") ? "bedwars" : loc.is("DUELS") ? "duels" : null;
        Sidebar side = ctx.game().sidebar();
        String title = side == null ? "" : side.title().replaceAll("§.", "").toUpperCase(Locale.ROOT);
        return title.contains("BED WARS") ? "bedwars" : title.contains("DUELS") ? "duels" : null;
    }
}
