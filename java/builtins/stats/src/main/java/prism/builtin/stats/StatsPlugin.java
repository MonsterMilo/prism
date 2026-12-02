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
    private static final int AT_ONCE = 3, COLUMNS = 6;
    private static final String WAIT = "§8…", NONE = "§8-";
    static final String[] WHERE = {"Bed Wars games", "Bed Wars games and lobbies"};
    static final String[] MODES = {"This mode", "Overall"};

    private PluginContext ctx;
    private Source hypixel;
    private Setting<Boolean> show, colours, tags, talk;
    private Setting<String> where, mode, sort;
    private final List<Setting<String>> slots = new ArrayList<>(), tagSlots = new ArrayList<>();
    private NametagLine tagLine;
    private final Pregame pregame = new Pregame(this);
    private Accounts accounts;
    private final List<TabColumn> columns = new ArrayList<>();
    private final List<Stat> shown = new ArrayList<>();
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
        where = gen.choice("where", "Show in", WHERE[0], WHERE).describe("Lobbies use more of your key");
        mode = gen.choice("mode", "Stats for", MODES[0], MODES).describe("Your game's mode, or all modes");
        colours = gen.toggle("colours", "Colours", true).describe("Prestige colours, and colour steps for each stat");
        Section tab = ctx.settings().section("tab", "Tab list").describe("Stat columns in the tab list");
        show = tab.toggle("show", "Stats in tab", true).describe("Adds stat columns to the tab list");
        Stat[] defaults = {Stat.STARS, Stat.FKDR, Stat.WLR, Stat.FINALS, Stat.WINS, Stat.WINSTREAK};
        for (int i = 0; i < COLUMNS; i++) {
            Setting<String> s = tab.choice("col" + (i + 1), "Column " + (i + 1), defaults[i].label, Stat.labels());
            if (i == 0) s.describe("Pick None to leave a column out");
            slots.add(s);
        }
        sort = tab.choice("sort", "Sort teams by", Stat.INDEX.label, Stat.labels()).describe("Stronger players first in each team");
        Section above = ctx.settings().section("nametags", "Name tags").describe("A line of stats above players' names");
        tags = above.toggle("show", "Stats above names", true);
        Stat[] tagDefaults = {Stat.STARS, Stat.FKDR, Stat.NONE};
        for (int i = 0; i < tagDefaults.length; i++) tagSlots.add(above.choice("stat" + (i + 1), "Stat " + (i + 1), tagDefaults[i].label, Stat.labels()));
        Section pre = ctx.settings().section("pregame", "Pregame").describe("Before the game starts, when names are hidden");
        talk = pre.toggle("talk", "Stats when players talk", true).describe("A line in chat with their stats, once each");
        tagLine = ctx.nametags().line("stats");
        accounts = new Accounts(ctx);
        new Lookup(this);

        for (Setting<String> s : slots) s.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        colours.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        mode.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        show.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        tags.onChange(v -> tagLine.clear());
        sort.onChange(v -> applySort());
        ctx.events().on(LocationEvent.class, e -> {
            clearCells();
            pregame.reset();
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

    /** The columns as the settings pick them (all removed and added again, in order). */
    private void rebuild() {
        if (stopped) return;
        for (TabColumn c : columns) c.remove();
        columns.clear();
        shown.clear();
        if (!show.get()) return;
        for (Setting<String> s : slots) {
            Stat stat = Stat.byLabel(s.get());
            if (stat == Stat.NONE || shown.contains(stat)) continue;
            shown.add(stat);
            columns.add(ctx.tab().column(stat.name().toLowerCase(Locale.ROOT), stat.heading));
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
            if (!active || !show.get()) return Double.NaN;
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
        boolean here = inBedWars(), tab = show.get() && !columns.isEmpty(), above = tags.get();
        boolean now = here && (tab || above);
        if (now && !hypixel.hasKey()) {   // nothing to show without the player's key
            noKey();
            now = false;
        }
        if (now != active) {
            active = now;
            if (!now) clearCells();
        }
        if (!now) return;
        long time = System.currentTimeMillis();
        String prefix = prefix();
        boolean colour = colours.get();
        Map<UUID, Bedwars> next = new ConcurrentHashMap<>();
        for (TabEntry e : ctx.game().tabList()) {
            UUID id = e.uuid();
            if (id == null || id.version() != 4) continue;   // Hypixel's NPCs and nicks aren't real accounts
            Looked l = lookUp(id, time);
            Bedwars b = l == null || l.player == null ? null : Bedwars.from(l.player, prefix);
            if (b != null) next.put(id, b);
            if (tab) {
                for (int c = 0; c < columns.size(); c++) {
                    String text = b != null ? shown.get(c).cell(b, colour) : l == null || l.pending ? WAIT : NONE;
                    columns.get(c).set(id, text);
                }
            }
            tagLine.set(id, above && b != null ? line(b, tagSlots, colour) : null);
        }
        current = next;
    }

    /** The stats a line shows (name tags, chat), each with its heading except stars. */
    String line(Bedwars b, List<Setting<String>> picks, boolean colour) {
        StringBuilder out = new StringBuilder();
        for (Setting<String> p : picks) {
            Stat s = Stat.byLabel(p.get());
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
        return loc == null ? "" : Bedwars.prefix(loc.mode());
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

    /** In Bed Wars (a game, or a lobby when picked), from Hypixel's Mod API or else the scoreboard. */
    private boolean inBedWars() {
        Location loc = ctx.hypixel().location();
        if (loc != null) return loc.is("BEDWARS") && (loc.inGame() || WHERE[1].equals(where.get()));
        Sidebar side = ctx.game().sidebar();
        return side != null && side.title().replaceAll("§.", "").toUpperCase(Locale.ROOT).contains("BED WARS");
    }
}
