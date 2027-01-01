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
import prism.api.chat.Style;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.nicks.NickNamedEvent;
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
 * the tab list (asked again after 30 minutes), a few at a time, and keeps to Hypixel's rate limit
 * through Prism's shared Hypixel source.
 */
public final class StatsPlugin implements Plugin {
    private static final long RETRY_MS = 2 * 60_000, FRESH_MS = 30 * 60_000;
    private static final int AT_ONCE = 3, COLUMNS = 10, TAG_STATS = 3, KEEP = 1000;
    private static final String WAIT = "§8…", NONE = "§8-";
    static final String[] MODES = {"This mode", "Overall"};

    private PluginContext ctx;
    private Source hypixel, aurora;
    private Setting<Boolean> show, colours, tags, talk, replays, others;
    /** Other games' columns, made once per game. */
    private final Map<String, List<Columns.Col>> otherCols = new ConcurrentHashMap<>();
    static final String OTHER = "other_";
    private Setting<String> mode, sort;
    private Setting<List<String>> picks, tagPicks, duelPicks, duelTagPicks, skyPicks, skyTagPicks;
    private static final List<Columns.Col> BEDWARS = Columns.bedwars(), DUELS = Columns.duels(), SKYWARS = Columns.skywars();
    private Guilds guilds;
    private Monthly monthly;
    private Pings pings;
    private prism.api.settings.Setting<String> period;
    /** The game the columns are for: "bedwars", "duels", "skywars" or null (none). */
    private volatile String game;
    private NametagLine tagLine;
    /** Nicks that Nicks named this server: their tab UUID -> the real account. */
    private final Map<UUID, UUID> named = new ConcurrentHashMap<>();
    private final Pregame pregame = new Pregame(this);
    private Accounts accounts;
    private final List<TabColumn> columns = new ArrayList<>();
    private final List<Columns.Col> shown = new ArrayList<>();
    /** Each player's answer, asked again after {@code FRESH_MS} (the oldest go past {@code KEEP}). */
    private final Map<UUID, Looked> looked = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<UUID, Looked>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<UUID, Looked> e) { return size() > KEEP; }
    });
    /** Everyone in tab with stats, for the current mode (rebuilt every refresh; the sort reads it). */
    private volatile Map<UUID, Bedwars> current = new ConcurrentHashMap<>();
    private final AtomicInteger asking = new AtomicInteger();
    private volatile boolean active, toldNoKey, toldNoMonthKey, stopped;

    /** A player's reply from Hypixel: their player object, or null when Hypixel has no such player. */
    static final class Looked {
        final Object player;
        final long at;
        final boolean pending, failed;
        /** Why it failed, short ("key refused", "rate limited"), or "". */
        final String why;

        Looked(Object player, long at, boolean pending, boolean failed) { this(player, at, pending, failed, ""); }

        Looked(Object player, long at, boolean pending, boolean failed, String why) {
            this.player = player;
            this.at = at;
            this.pending = pending;
            this.failed = failed;
            this.why = why == null ? "" : why;
        }
    }

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        hypixel = ctx.sources().hypixel();
        Section gen = ctx.settings().section("general", "General");
        mode = gen.choice("mode", "Stats for", MODES[1], MODES).describe("Only the mode you're in, or all modes");
        colours = gen.toggle("colours", "Colours", true).describe("Prestige colours, and colour steps for each stat");
        Section tab = ctx.settings().section("tab", "Tab list").describe("Stat columns in the tab list");
        show = tab.toggle("show", "Stats in tab", true).describe("Adds stat columns to the tab list");
        picks = tab.columns("columns", "Bed Wars columns", COLUMNS, labels(Stat.STARS, Stat.FKDR, Stat.WLR, Stat.FINALS, Stat.WINS),
                Columns.options(BEDWARS)).describe("Drag to reorder").needs(show);
        sort = tab.choice("sort", "Sort teams by", Stat.INDEX.label, Stat.labels()).describe("Stronger players first in each team").needs(show);
        replays = tab.toggle("replays", "In replays", false).describe("Stats for the players in a Hypixel replay").needs(show);
        aurora = ctx.sources().source("aurora", "Aurora", "Monthly stats, stats without a Hypixel key", "api.bordic.xyz").key("?key")
                .optionalKey();   // its saved Hypixel profiles need no key
        Source urchin = ctx.sources().source("urchin", "Urchin", "Monthly stats", "api.urchin.gg").key("X-API-Key");
        monthly = new Monthly(aurora, urchin, () -> period != null && "This month".equals(period.get()));
        Section above = ctx.settings().section("nametags", "Name tags").describe("A line of stats above players' names");
        tags = above.toggle("show", "Stats above names", true);
        tagPicks = above.picks("stats", "Bed Wars stats", TAG_STATS, labels(Stat.STARS, Stat.FKDR), Stat.pickable())
                .describe("Up to " + TAG_STATS + ", in the order you click them").needs(tags);
        Section pre = ctx.settings().section("pregame", "Pregame").describe("Before the game starts, when names are hidden");
        talk = pre.toggle("talk", "Stats when players talk", false).describe("A line in chat with their stats, once each");
        Section du = ctx.settings().section("duels", "Duels").fold();
        duelPicks = du.columns("tab", "Tab columns", COLUMNS, list("Title", "WLR", "Wins", "Winstreak"), Columns.options(DUELS))
                .describe("Drag to reorder");
        duelTagPicks = du.picks("nametags", "Stats above names", TAG_STATS, list("Title", "WLR"), DuelStat.labels());
        Section sw = ctx.settings().section("skywars", "SkyWars").fold();
        skyPicks = sw.columns("tab", "Tab columns", COLUMNS, list("Level", "KDR", "WLR", "Wins"), Columns.options(SKYWARS))
                .describe("Drag to reorder");
        skyTagPicks = sw.picks("nametags", "Stats above names", TAG_STATS, list("Level", "KDR"), SkyStat.labels());
        Section og = ctx.settings().section("others", "Other games").fold()
                .describe("Murder Mystery, Mega Walls, UHC, Blitz, Pit, Wool Games and other PvP games");
        others = og.toggle("on", "Stats in other games", true).describe("Tab columns and name tags in these games");
        Section month = ctx.settings().section("monthly", "Monthly stats").fold()
                .describe("Where the Monthly columns come from");
        period = month.choice("period", "Period", "Last 30 days", "Last 30 days", "This month")
                .describe("Which days the monthly columns count");
        month.source(aurora);
        month.source(urchin);
        tagLine = ctx.nametags().line("stats");
        accounts = new Accounts(ctx);
        guilds = new Guilds(hypixel);
        pings = new Pings(ctx.sources().source("prism", "Prism", "Players' pings", "bedwars-backend.onrender.com"));
        new Lookup(this);
        SessionWindow.register(ctx, new Session(this));

        picks.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        duelPicks.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        skyPicks.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        colours.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        mode.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        show.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        replays.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        others.onChange(v -> ctx.scheduler().runOnClientThread(this::rebuild));
        tags.onChange(v -> tagLine.clear());
        sort.onChange(v -> applySort());
        ctx.events().on(NickNamedEvent.class, e -> named.put(e.nick(), e.account()));
        ctx.events().on(LocationEvent.class, e -> {
            named.clear();
            clearCells();
            pregame.reset();
            rebuild();   // Bed Wars and Duels have their own columns
        });
        ctx.events().on(ChatReceiveEvent.class, pregame::chat);
        ctx.events().on(prism.api.stats.StatsRequest.class, this::onStatsRequest);
        ctx.scheduler().runOnClientThread(this::rebuild);   // reads the game, so on its thread
        applySort();
        ctx.scheduler().every(1000, this::refresh);
    }

    @Override
    public void onDisable() {
        stopped = true;   // Prism removes the columns and the sort itself
        columns.clear();
        looked.clear();
        if (guilds != null) guilds.clear();
        if (monthly != null) monthly.clear();
        if (pings != null) pings.clear();
    }

    /** The columns as the settings pick them for the game you're in (all removed and added again, in order). */
    private void rebuild() {
        if (stopped) return;
        for (TabColumn c : columns) c.remove();
        columns.clear();
        shown.clear();
        game = game();
        if (!show.get() || game == null) return;
        List<Columns.Col> all = cols(game);
        List<String> order = game.startsWith(OTHER) ? java.util.Arrays.asList(Columns.labels(all)) : layout(game).get();
        for (String label : order) {
            Columns.Col c = Columns.find(all, label);
            if (c == null || shown.contains(c)) continue;
            shown.add(c);
            columns.add(ctx.tab().column(c.id(game), c.heading));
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
        boolean replay = replay();
        boolean tab = show.get() && !columns.isEmpty(), above = tags.get() && !replay;
        boolean on = now != null && (tab || above);
        Source from = statsFrom();
        if (from != lookedFrom) {   // a key added or Aurora turned on/off: what was looked up came from elsewhere
            lookedFrom = from;
            generation.incrementAndGet();
            looked.clear();
        }
        if (on && from == null) {   // nothing to show without the player's key (or Aurora), except pings
            noKey();
            on = tab && shown.stream().anyMatch(c -> c.ping);
        } else if (on && from == aurora) auroraNote();
        if (on != active) {
            active = on;
            if (!on) clearCells();
        }
        if (!on) return;
        long time = System.currentTimeMillis();
        String prefix = prefix();
        boolean colour = colours.get(), wantGuild = false, wantMonth = false, wantPing = false;
        for (Columns.Col c : shown) {
            wantGuild |= c.guild && from != null;   // guilds need the key too
            wantMonth |= c.monthly;
            wantPing |= c.ping;
        }
        if (wantMonth && tab && !monthly.hasKey()) noMonthKey();
        Games.Game other = now.startsWith(OTHER) ? Games.byType(now.substring(OTHER.length())) : null;
        Location here = ctx.hypixel().location();
        String otherMode = here == null ? null : here.mode();
        Map<UUID, Bedwars> next = new ConcurrentHashMap<>();
        for (TabEntry e : ctx.game().tabList()) {
            UUID id = e.uuid();
            if (id == null || (replay && viewer(e))) continue;   // people watching the replay aren't in the game
            // Hypixel's NPCs and nicks aren't real accounts; a nick Nicks named shows its player's stats
            UUID account = id.version() == 4 ? id : named.get(id);
            // a replay's players aren't their real accounts (version 2 UUIDs, names ending in §r): found by
            // name (Hypixel's NPCs have random ones)
            String name = plain(e.name());
            if (account == null && replay && !NPC_NAME.matcher(name).matches()) account = accounts.peek(name);
            if (account == null) continue;
            Looked l = from == null ? null : lookUp(account, time);
            boolean known = l != null && l.player != null;
            Columns.View v = new Columns.View();
            if (known) {
                v.player = l.player;
                if (now.equals("bedwars")) v.bedwars = Bedwars.from(l.player, prefix);
                else if (now.equals("duels")) v.duels = Duels.from(l.player, prefix);
                else if (now.equals("skywars")) v.sky = Sky.from(l.player, prefix);
                else if (other != null) {
                    v.other = other.stats(l.player);
                    v.otherMode = otherMode;
                }
            }
            if (wantGuild && tab) {
                v.guild = guilds.of(account);
                v.guildPending = v.guild == null;
            }
            if (wantMonth && tab) {
                v.month = monthly.of(account);
                v.prefix = prefix;
            }
            if (wantPing && tab) v.ping = pings.of(account);
            if (v.bedwars != null) next.put(id, v.bedwars);
            if (tab) {
                for (int c = 0; c < columns.size(); c++) {
                    Columns.Col col = shown.get(c);
                    String text = known || col.guild || col.monthly || col.ping ? col.cell.of(v, colour) : null;
                    if (text == null) text = from != null && !known && (l == null || l.pending) ? WAIT : NONE;
                    columns.get(c).set(id, text);
                }
            }
            String line = !above || !known ? null : v.bedwars != null ? line(v.bedwars, tagPicks.get(), colour)
                    : v.duels != null ? duelLine(v.duels, colour) : v.sky != null ? skyLine(v.sky, colour)
                    : other != null && v.other != null ? otherLine(other, v.other, otherMode, colour) : null;
            tagLine.set(id, line);
        }
        current = next;
        if (wantMonth && tab) monthly.flush();
        if (wantPing && tab) pings.flush();
    }

    /** SkyWars stats for a name tag, each with its heading except the level. */
    private String skyLine(Sky sky, boolean colour) {
        StringBuilder out = new StringBuilder();
        for (String p : skyTagPicks.get()) {
            SkyStat s = SkyStat.byLabel(p);
            if (s == null) continue;
            if (out.length() > 0) out.append(' ');
            if (s != SkyStat.LEVEL) out.append("§7").append(s.heading).append(' ');
            out.append(s.cell(sky, colour));
        }
        return out.toString();
    }

    /** Another game's stats for a name tag: its first two columns, each with its heading except a level. */
    private static String otherLine(Games.Game g, Map<String, Object> s, String mode, boolean colour) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(2, g.defs.size()); i++) {
            Games.Def d = g.defs.get(i);
            if (out.length() > 0) out.append(' ');
            if (d.level == null || d.label.endsWith("%")) out.append("§7").append(d.heading).append(' ');
            out.append(d.cell(s, mode, colour));
        }
        return out.toString();
    }

    private List<Columns.Col> cols(String game) {
        if (game.startsWith(OTHER)) {
            Games.Game g = Games.byType(game.substring(OTHER.length()));
            return g == null ? java.util.Collections.<Columns.Col>emptyList() : otherCols.computeIfAbsent(g.type, k -> Columns.other(g));
        }
        return game.equals("duels") ? DUELS : game.equals("skywars") ? SKYWARS : BEDWARS;
    }

    private Setting<List<String>> layout(String game) {
        return game.equals("duels") ? duelPicks : game.equals("skywars") ? skyPicks : picks;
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
        ctx.game().say(Style.WARN + "Add your Hypixel key in Sources and keys to see stats");
    }

    private String toldAurora;

    /** Once a session for each reason: stats come from Aurora's saved profiles, which can be behind. */
    void auroraNote() {
        String why = hypixel.hasKey() ? "your Hypixel key was refused" : "no Hypixel key";
        if (why.equals(toldAurora)) return;
        toldAurora = why;
        ctx.game().say("Stats from Aurora" + Style.SEP + why + ", so they can be out of date");
    }

    /**
     * Where players' stats come from: Hypixel with the player's key, else (no key, or Hypixel refused it,
     * e.g. expired) Aurora's saved profiles, else null.
     */
    Source statsFrom() {
        if (hypixel.hasKey() && !hypixel.keyRefused()) return hypixel;
        return aurora != null && aurora.usable() ? aurora : null;
    }

    private java.util.concurrent.CompletableFuture<Reply> profile(UUID id) {
        Source s = statsFrom();
        String plain = id.toString().replace("-", "");
        if (s == null) s = hypixel;   // answers "no key"
        return s == aurora ? aurora.get("/v3/cache/hypixel?uuid=" + plain) : hypixel.get("/v2/player?uuid=" + plain);
    }

    /** One hint per session when a monthly column is shown without a key for it. */
    private void noMonthKey() {
        if (toldNoMonthKey) return;
        toldNoMonthKey = true;
        ctx.game().say(Style.WARN + "Add an Aurora or Urchin key in Sources and keys to see monthly stats");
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
        if (replay()) return "bedwars".equals(game) ? Bedwars.prefix(replayMode()) : "";
        Location loc = ctx.hypixel().location();
        if (loc == null) return "";
        return loc.is("DUELS") ? Duels.prefix(loc.mode()) : loc.is("SKYWARS") ? Sky.suffix(loc.mode()) : Bedwars.prefix(loc.mode());
    }

    private static List<String> list(String... labels) { return java.util.Arrays.asList(labels); }

    private static List<String> labels(Stat... stats) {
        List<String> out = new ArrayList<>();
        for (Stat s : stats) out.add(s.label);
        return out;
    }

    PluginContext ctx() { return ctx; }

    Source hypixel() { return hypixel; }

    Accounts accounts() { return accounts; }

    boolean coloured() { return colours.get(); }

    Guilds guilds() { return guilds; }

    Monthly monthly() { return monthly; }

    Pings pings() { return pings; }

    /** The Bed Wars tab columns picked, in order (labels). */
    List<String> bedwarsPicks() { return picks.get(); }

    static List<Columns.Col> bedwarsCols() { return BEDWARS; }

    String period() { return period == null ? "Last 30 days" : period.get(); }

    boolean talkOn() { return talk.get(); }

    String modePrefix() { return prefix(); }

    /** How long a StatsRequest waits for the monthly stats. */
    private static final long REQUEST_WAIT = 4000, REQUEST_POLL = 300;

    /**
     * Another plugin asks for a player's stars and FKDRs (Auto requeue's Smart mode). Goes through the
     * tab's own lookups (shared, limited, never asked twice), and waits a few seconds for the answers.
     */
    private void onStatsRequest(prism.api.stats.StatsRequest r) {
        if (stopped || (statsFrom() == null && !monthly.hasKey())) return;
        r.take();
        answerWhenKnown(r, System.currentTimeMillis() + REQUEST_WAIT);
    }

    private void answerWhenKnown(prism.api.stats.StatsRequest r, long until) {
        if (stopped) {
            r.answer().complete(new prism.api.stats.StatsRequest.Answer(Double.NaN, Double.NaN, Double.NaN));
            return;
        }
        long now = System.currentTimeMillis();
        Looked l = statsFrom() == null ? null : lookUp(r.account(), now);
        boolean lifeKnown = statsFrom() == null || (l != null && !l.pending);
        Map<String, Object> m = monthly.hasKey() ? monthly.of(r.account()) : Monthly.NO_KEY;
        if (m == null) monthly.flush();
        if ((!lifeKnown || m == null) && now < until) {
            ctx.scheduler().later(REQUEST_POLL, () -> answerWhenKnown(r, until));
            return;
        }
        double stars = Double.NaN, fkdr = Double.NaN, month = Double.NaN;
        if (l != null && l.player != null) {
            Bedwars b = Bedwars.from(l.player, "");
            stars = b.star;
            fkdr = b.fkdr();
        }
        if (m != null && m != Monthly.NO_KEY && m != Monthly.UNKNOWN) {
            Bedwars b = Monthly.stats(m, "");
            if (b != null) month = b.fkdr();
        }
        r.answer().complete(new prism.api.stats.StatsRequest.Answer(stars, fkdr, month));
    }

    /** A player's stats for chat: the saved answer while fresh, else Hypixel's (not limited like the tab's). */
    java.util.concurrent.CompletableFuture<Looked> fetch(UUID id) {
        Looked l = looked.get(id);
        if (l != null && !l.pending && !l.failed)
            return java.util.concurrent.CompletableFuture.completedFuture(l);
        int asked = generation.get();
        return profile(id).thenApply(r -> {
            Looked n = read(r, l);
            if (generation.get() == asked) looked.put(id, n);
            return n;
        });
    }

    private void ask(UUID id, long time) {
        if (asking.get() >= AT_ONCE) return;
        Looked before = looked.get(id);
        looked.put(id, new Looked(before == null ? null : before.player, time, true, false));
        asking.incrementAndGet();
        int asked = generation.get();
        profile(id).whenComplete((r, t) -> {
            asking.decrementAndGet();
            if (generation.get() == asked) looked.put(id, read(r, before));
        });
    }

    /** Where the saved lookups came from; they're dropped when that changes. */
    private volatile Source lookedFrom;
    /** Bumped when the saved lookups are dropped, so answers still on their way are thrown away. */
    private final java.util.concurrent.atomic.AtomicInteger generation = new java.util.concurrent.atomic.AtomicInteger();

    /** A failed reply in a few words. */
    static String why(Reply r) {
        if (r == null) return "no answer";
        if (r.status() == 401 || r.status() == 403) return "key refused";
        if (r.status() == 429) return "rate limited";
        if (r.status() == 404) return "no saved stats";
        if (r.status() != 0) return "Hypixel answered " + r.status();
        return r.error() == null || r.error().isEmpty() ? "no answer" : r.error();
    }

    private Looked read(Reply r, Looked before) {
        long now = System.currentTimeMillis();
        Object old = before == null ? null : before.player;
        if (r == null || !r.ok()) {
            if (r != null && r.status() != 0) ctx.log().warn("Hypixel answered " + r.status() + " for a player");
            return new Looked(old, now, false, true, why(r));
        }
        try {
            Object body = Json.parse(r.body());
            Object player = Json.at(body, "player");
            return new Looked(Trim.player(player), now, false, false);
        } catch (RuntimeException e) {
            ctx.log().warn("bad reply from Hypixel: " + e.getMessage());
            return new Looked(old, now, false, true, "bad reply");
        }
    }

    /** The game you're playing ("bedwars", "duels" or "skywars"; not a lobby), from Hypixel's Mod API or else the scoreboard. */
    String game() {
        if (replay()) return replays.get() ? replayGame() : null;
        Location loc = ctx.hypixel().location();
        if (loc != null) {
            if (!loc.inGame()) return null;
            if (loc.is("BEDWARS")) return "bedwars";
            if (loc.is("DUELS")) return "duels";
            if (loc.is("SKYWARS")) return "skywars";
            Games.Game g = others.get() ? Games.byType(loc.type()) : null;
            return g == null ? null : OTHER + g.type;
        }
        Sidebar side = ctx.game().sidebar();
        if (side != null && side.lobby()) return null;
        String title = side == null ? "" : side.title().replaceAll("§.", "").toUpperCase(Locale.ROOT);
        return title.contains("BED WARS") ? "bedwars" : title.contains("DUELS") ? "duels" : title.contains("SKYWARS") ? "skywars" : null;
    }

    /** Hypixel's NPCs: a random name of ten lower-case letters and digits. */
    private static final java.util.regex.Pattern NPC_NAME = java.util.regex.Pattern.compile("[a-z0-9]{10}");

    /** Someone watching a replay: Hypixel puts "[Viewer]" before their name in tab. */
    static boolean viewer(TabEntry e) {
        String shown = (e.team() == null ? "" : e.team().prefix()) + " " + (e.displayName() == null ? "" : e.displayName());
        return shown.replaceAll("§.", "").contains("[Viewer]");
    }

    /** Watching a Hypixel replay: its Mod API location, or the sidebar's REPLAY title. */
    boolean replay() {
        Location loc = ctx.hypixel().location();
        if (loc != null && (loc.is("REPLAY") || (loc.server() != null && loc.server().toLowerCase(Locale.ROOT).startsWith("replay")))) return true;
        Sidebar side = ctx.game().sidebar();
        return side != null && plain(side.title()).equals("REPLAY");
    }

    /** The replay's game from its sidebar ("Game: Bed Wars"); Bed Wars when it doesn't say. */
    private String replayGame() {
        String g = replayLine("GAME:");
        if (g == null || g.contains("BED WARS")) return "bedwars";
        return g.contains("DUELS") ? "duels" : g.contains("SKYWARS") ? "skywars" : null;
    }

    /** The replay's Bed Wars mode from its sidebar ("Mode: Solo"), as the Mod API names it; null when it doesn't say. */
    private String replayMode() {
        String m = replayLine("MODE:");
        if (m == null) return null;
        if (m.contains("SOLO")) return "BEDWARS_EIGHT_ONE";
        if (m.contains("DOUBLES")) return "BEDWARS_EIGHT_TWO";
        if (m.contains("3V3V3V3")) return "BEDWARS_FOUR_THREE";
        if (m.contains("4V4V4V4")) return "BEDWARS_FOUR_FOUR";
        if (m.contains("4V4")) return "BEDWARS_TWO_FOUR";
        return null;
    }

    /** What a sidebar line starting with {@code label} says, upper case, or null. */
    private String replayLine(String label) {
        Sidebar side = ctx.game().sidebar();
        if (side == null) return null;
        for (String line : side.lines()) {
            String l = plain(line).toUpperCase(Locale.ROOT);
            if (l.startsWith(label)) return l.substring(label.length()).trim();
        }
        return null;
    }

    private static String plain(String s) { return s == null ? "" : s.replaceAll("§.", "").trim(); }
}
