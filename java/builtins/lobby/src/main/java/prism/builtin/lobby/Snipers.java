package prism.builtin.lobby;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import prism.api.PluginContext;
import prism.api.Scheduler;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.command.CommandCall;
import prism.api.command.CommandException;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.hypixel.Location;
import prism.api.json.Json;
import prism.api.lobby.PregameEvent;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.source.Reply;
import prism.api.source.Source;
import prism.api.game.TabEntry;
import prism.api.tags.PlayerTaggedEvent;
import prism.api.tags.TagsScan;

/**
 * Sniper finder, a section of Pregame: keeps a list of snipers (Urchin's and Aurora's from Prism's
 * shared lists, sniper tags in your games, and anyone added with /sniper add), checks where they are
 * in the background, and when you join a Bed Wars pregame warns if one of them is on your mode and map. Status comes from shmeado.club (no key,
 * a check every few seconds; pregame snipers go first). Never from the player's Hypixel key:
 * Hypixel's API policy forbids session tracking and tracking specific players, so a key used this
 * way could be terminated. Players who hide their online status can't be found and are skipped.
 */
final class Snipers {
    /** Shmeado answers about 20 checks a minute before it starts refusing. */
    private static final long SHMEADO_GAP = 3_500;
    /** After shmeado says "too many requests". */
    private static final long SHMEADO_PAUSE = 60_000;
    /** A failed check is tried again after this long. */
    private static final long RETRY = 30_000;
    /**
     * Pregame check rounds: the first once Pregame says the lobby stays (not dodged for being open),
     * or after {@link #READY_WAIT} without word (Pregame off), then every {@link #ROUND_EVERY} until the
     * game starts, and at once when someone joins (at most every {@link #JOIN_ROUND_GAP}).
     */
    private static final long READY_WAIT = 2_500, ROUND_EVERY = 15_000, JOIN_ROUND_GAP = 3_000;
    /** "No snipers found" waits this long for the first round's answers. */
    private static final long NONE_WAIT = 20_000;
    /** "No snipers found" isn't said this close to the start, or once the game started. */
    private static final long NONE_LATE = 2_000;
    /** Time left before the game starts (from Pregame), Long.MAX_VALUE when unknown. */
    java.util.function.LongSupplier timeLeft = () -> Long.MAX_VALUE;
    private static final String START_LINE = "Protect your bed and destroy the enemy beds.";
    /** How often the shared Urchin list is asked for changes, and again after a failure. */
    private static final long SYNC_EVERY = 5 * 60_000, SYNC_RETRY = 60_000;
    /** Tag types seen in your games that put a player on the list. */
    private static final Set<String> KEEP = new HashSet<>(Arrays.asList("Sniper", "Possible Sniper", "Legit Sniper"));

    private PluginContext ctx;
    private final Finder finder = new Finder();
    private Setting<Boolean> on, sayNone, cheatersToo, scanLobbies;
    private Source shmeado, mojang, shared;
    /** A shared list on Prism's server: changes up to {@code to} (its clock) are in. */
    private static final class SharedList {
        final String path, label;
        long to, at;
        boolean busy;

        SharedList(String path, String label) {
            this.path = path;
            this.label = label;
        }
    }

    private final SharedList urchins = new SharedList("/prism/snipers", "Urchin"), auroras = new SharedList("/prism/snipers/aurora", "Aurora");
    /** When /sniper clear last asked to be confirmed. */
    private long clearAskedAt;
    private static final long CLEAR_CONFIRM = 15_000;
    private AlertKind sniperAlert, cheaterAlert;
    private Scheduler.Task timer;
    private Path file;
    private boolean dirty;
    private long savedAt, prunedAt, shmeadoAt, shmeadoPausedUntil;
    private boolean shmeadoBusy;
    /** Snipers to check before anyone else (this pregame's, and ones just added). */
    private final Set<UUID> urgent = new LinkedHashSet<>();

    /** The pregame you're in, or null. */
    private Pregame pregame;

    private static final class Pregame {
        final String mode, map;
        final long at;
        long nextRound;
        int rounds;
        boolean started, noneSaid;
        final Set<UUID> firstRound = new HashSet<>(), answered = new HashSet<>(), alerted = new HashSet<>();
        long firstRoundAt, lastRound;

        Pregame(String mode, String map, long at) {
            this.mode = mode;
            this.map = map;
            this.at = at;
            this.nextRound = at + READY_WAIT;
        }
    }

    /** Called from Pregame's onEnable, which made {@code s} (its "Sniper finder" section). */
    void start(PluginContext ctx, Section s) {
        this.ctx = ctx;
        on = s.toggle("on", "Sniper finder", false).describe("Warns when a known sniper is likely in your pregame");
        sayNone = s.toggle("none", "Say when none", true).describe("Says when no sniper was found").needs(on);
        cheatersToo = s.toggle("cheaters", "Cheaters too", true).describe("Also warns about Urchin-tagged cheaters").needs(on);
        scanLobbies = s.toggle("scan", "Scan lobbies", true).describe("Adds Aurora-tagged snipers seen in Bed Wars lobbies").needs(on);

        shmeado = ctx.sources().source("shmeado", "Shmeado", "Snipers' online status", "www.shmeado.club").optionalKey();
        mojang = ctx.sources().source("mojang", "Mojang", "Players' names to accounts", "api.mojang.com");
        shared = ctx.sources().source("prism", "Prism", "Urchin sniper tags and lobby sightings", "bedwars-backend.onrender.com");
        sniperAlert = ctx.alerts().kind("sniper", "Sniper", 0xFFFF5555, Route.CARD, Route.CHAT, Route.SOUND).priority(6);

        cheaterAlert = ctx.alerts().kind("lobbycheater", "Cheater in pregame", 0xFFFF5555, Route.CARD, Route.CHAT, Route.SOUND).tag("Cheater").priority(5);

        file = ctx.dataFolder().resolve("snipers.json");
        scanFile = ctx.dataFolder().resolve("scanned.json");
        moveOldList();
        load();
        loadScanned();

        ctx.events().on(PlayerTaggedEvent.class, this::onTagged);
        ctx.events().on(PregameEvent.class, this::onPregame);
        ctx.events().on(LocationEvent.class, e -> ctx.scheduler().runOnClientThread(() -> onLocation(e.location())));
        ctx.events().on(ChatReceiveEvent.class, e -> {
            if (e.type() != ChatReceiveEvent.Type.ACTION_BAR && pregame != null && e.message().trim().equals(START_LINE)) {
                pregame.started = true;
                if (!party.isEmpty()) {
                    finder.partyGame(party, System.currentTimeMillis());
                    dirty = true;
                }
            }
        });
        ctx.commands().register(Command.builder("sniper")
                .alias("snipers")
                .description("Your sniper list: add, remove, clear")
                .usage("[page | add|remove <name> | clear]")
                .executes(this::command)
                .build());
        timer = ctx.scheduler().every(500, this::tick);
        Location here = ctx.hypixel().location();
        if (here != null) ctx.scheduler().runOnClientThread(() -> onLocation(here));
    }

    void stop() {
        if (timer != null) timer.cancel();
        save();
        saveScanned();
    }

    // ------------------------------------------------------------------ the list

    private void onTagged(PlayerTaggedEvent e) {
        if (!on.get()) return;
        Set<String> kept = new LinkedHashSet<>();
        for (String t : e.tags()) if (KEEP.contains(t)) kept.add(t);
        if (kept.isEmpty()) return;
        boolean fresh = finder.met(e.account(), e.name(), String.join(", ", kept), System.currentTimeMillis());
        if (fresh) urgent.add(e.account());   // in your game right now: one check tells if they hide their status
        dirty = true;
    }

    /**
     * Asks a shared list what changed since last time: Urchin's sniper tags (kept by Prism's server from
     * TrickAPI's live feed), or Aurora's snipers among the players seen in Bed Wars lobbies. New snipers go
     * on the list, ones who lost the tag come off.
     */
    private void sync(SharedList l, long now) {
        if (l.busy || now < l.at || !on.get() || !shared.usable()) return;
        l.busy = true;
        l.at = now + SYNC_EVERY;
        shared.get(l.path + "?since=" + l.to).whenComplete((r, err) -> ctx.scheduler().runOnClientThread(() -> {
            l.busy = false;
            Object body = r != null && r.ok() ? Json.parse(r.body()) : null;
            Object players = Json.at(body, "players");
            if (!(players instanceof List)) {
                l.at = System.currentTimeMillis() + SYNC_RETRY;
                return;
            }
            long t = System.currentTimeMillis();
            int added = 0;
            for (Object p : (List<?>) players) {
                UUID id = uuid(Json.str(p, "uuid"));
                if (id == null) continue;
                List<String> tags = new ArrayList<>();
                Object list = Json.at(p, "tags");
                if (list instanceof List) for (Object tag : (List<?>) list) if (tag instanceof String) tags.add((String) tag);
                boolean active = Boolean.TRUE.equals(Json.at(p, "active"));
                boolean had = finder.get(id) != null;
                String name = Json.str(p, "name");
                if (l == auroras ? finder.aurora(id, name, tags, active, t) : finder.urchin(id, name, tags, active, t)) {
                    dirty = true;
                    if (finder.get(id) == null) urgent.remove(id);
                    else if (!had) added++;
                }
            }
            long next = Json.num(body, "now", l.to).longValue();
            if (next > l.to) {
                l.to = next;
                dirty = true;
            }
            if (Boolean.TRUE.equals(Json.at(body, "more"))) l.at = 0;   // more waiting: ask again next tick
            if (added > 0) ctx.log().info("snipers: " + added + " new from " + l.label);
        }));
    }

    /** A UUID with or without dashes, or null. */
    private static UUID uuid(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.length() == 32) t = t.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5");
        try {
            return UUID.fromString(t);
        } catch (IllegalArgumentException bad) {
            return null;
        }
    }

    private void command(CommandCall call) throws CommandException {
        List<String> args = call.args();
        String sub = args.isEmpty() ? "list" : args.get(0).toLowerCase(Locale.ROOT);
        if (sub.matches("\\d{1,4}")) {
            showList(Integer.parseInt(sub));
            return;
        }
        switch (sub) {
            case "list":
                if (args.size() > 1 && !args.get(1).matches("\\d{1,4}")) throw new CommandException("Usage: /sniper list [page]");
                showList(args.size() > 1 ? Integer.parseInt(args.get(1)) : 1);
                return;
            case "clear":
                clearList();
                return;
            case "add":
            case "remove":
                if (args.size() < 2 || !args.get(1).matches("\\w{1,16}")) throw new CommandException("Usage: /sniper " + sub + " <name>");
                if (sub.equals("add")) addByName(args.get(1));
                else removeByName(args.get(1));
                return;
            default:
                throw new CommandException("Usage: /sniper [page | add|remove <name> | clear]");
        }
    }

    private void addByName(String name) {
        mojang.get("/users/profiles/minecraft/" + name).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
            String id = r.ok() ? Json.str(Json.parse(r.body()), "id") : null;
            String real = r.ok() ? Json.str(Json.parse(r.body()), "name") : null;
            if (id == null || id.length() != 32) {
                boolean none = r.ok() || r.status() == 204 || r.status() == 404;
                ctx.game().say(none ? "No player named " + Style.VALUE + name : "Couldn't look up " + Style.VALUE + name + Style.TEXT + ", try again");
                return;
            }
            UUID uuid = UUID.fromString(id.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5"));
            Finder.Entry had = finder.get(uuid);
            if (had != null && had.state == Finder.State.HIDDEN) had.state = Finder.State.NEW;   // asked for again: check once more
            finder.add(uuid, real, had != null && had.why != null ? had.why : "Added", System.currentTimeMillis(), false);
            finder.get(uuid).manual = true;
            finder.get(uuid).priority = true;   // ahead of the rest whenever due, until the game closes
            urgent.add(uuid);
            dirty = true;
            save();
            ctx.game().say("Added " + ctx.game().name(real) + " to your snipers" + (on.get() ? "" : Style.DIM + " (Sniper finder is off)"));
        }));
    }

    private void removeByName(String name) {
        Finder.Entry e = finder.byName(name);
        if (e == null) {
            ctx.game().say(Style.VALUE + name + Style.TEXT + " isn't on your list");
            return;
        }
        finder.remove(e.id);
        urgent.remove(e.id);
        dirty = true;
        save();
        ctx.game().say("Removed " + ctx.game().name(e.name));
    }

    /** /sniper clear asks first; the same command again within {@link #CLEAR_CONFIRM} clears. */
    private void clearList() {
        long now = System.currentTimeMillis();
        int own = 0;
        for (Finder.Entry e : finder.all()) if (!Finder.shared(e)) own++;
        if (own == 0) {
            ctx.game().say("Nothing to clear" + Style.DIM + " · shared snipers stay");
            return;
        }
        if (now - clearAskedAt > CLEAR_CONFIRM) {
            clearAskedAt = now;
            ctx.game().say("Clear " + Style.NUMBER + own + Style.TEXT + " of your snipers? Type "
                    + Style.VALUE + "/sniper clear" + Style.TEXT + " again" + Style.DIM + " · shared ones stay");
            return;
        }
        clearAskedAt = 0;
        int n = finder.clearOwn();
        urgent.removeIf(id -> finder.get(id) == null);
        dirty = true;
        save();
        ctx.game().say("Cleared your snipers" + Style.DASH + Style.NUMBER + n);
    }

    private static final int PAGE = 12;

    private void showList(int page) {
        List<Finder.Entry> list = new ArrayList<>(finder.all());
        if (list.isEmpty()) {
            ctx.game().say("No snipers yet" + Style.DASH + "tagged snipers show up here, or /sniper add <name>"
                    + (on.get() ? "" : Style.DIM + " · Sniper finder is off"));
            return;
        }
        long now = System.currentTimeMillis();
        if (!on.get()) {   // nobody is checked while it's off: old places would read as "0 online"
            ctx.game().say("Snipers" + Style.SEP + Style.NUMBER + list.size() + Style.TEXT + " listed, " + Style.BAD + "Sniper finder is off"
                    + Style.DIM + " · turn it on in Pregame");
            return;
        }
        list.sort(Comparator.comparingInt((Finder.Entry e) -> e.state.ordinal() == 0 ? 9 : e.state.ordinal()).thenComparingLong(e -> -e.onlineAt));
        int bw = 0, hidden = 0;
        for (Finder.Entry e : list) {
            if (e.state == Finder.State.BEDWARS || e.state == Finder.State.ONLINE) bw++;
            if (e.state == Finder.State.HIDDEN) hidden++;
        }
        int pages = (list.size() + PAGE - 1) / PAGE;
        page = Math.max(1, Math.min(page, pages));
        ctx.game().say("Snipers" + Style.SEP + Style.NUMBER + list.size() + Style.TEXT + " listed, " + Style.NUMBER + bw + Style.TEXT + " online"
                + (hidden > 0 ? ", " + Style.NUMBER + hidden + Style.TEXT + " hidden" : "")
                + (pages > 1 ? Style.DIM + " · page " + page + "/" + pages : ""));
        for (Finder.Entry e : list.subList((page - 1) * PAGE, Math.min(list.size(), page * PAGE))) {
            ctx.game().say(Style.VALUE + e.name + Style.DASH + where(e, now), e.why == null ? null : Style.TEXT + e.why);
        }
        if (page < pages) ctx.game().say(Style.DIM + "/sniper " + (page + 1) + " for the next page");
    }

    private static String where(Finder.Entry e, long now) {
        switch (e.state) {
            case BEDWARS:
                return "§a" + Finder.mode(e.mode) + (e.map != null ? Style.TEXT + " on " + Style.PLACE + e.map : "");
            case ONLINE: return "§aOnline";
            case OFFLINE: return Style.DIM + "Offline" + (e.onlineAt > 0 ? " · seen " + ago(now - e.onlineAt) + " ago" : "");
            case HIDDEN: return Style.DIM + "Hides status";
            default: return Style.DIM + "Not checked yet";
        }
    }

    private static String ago(long ms) {
        long m = ms / 60_000;
        if (m < 60) return Math.max(1, m) + "m";
        if (m < 48 * 60) return (m / 60) + "h";
        return (m / 1440) + "d";
    }

    // ------------------------------------------------------------------ pregame

    private void onLocation(Location loc) {
        if (dirty) save();   // the screen changes now, so a short hitch doesn't show
        boolean bw = loc != null && loc.is("BEDWARS") && loc.inGame() && loc.map() != null && loc.mode() != null;
        if (bw && pregame != null && loc.mode().equals(pregame.mode) && loc.map().equals(pregame.map) && !pregame.started
                && System.currentTimeMillis() - pregame.at < 5_000) return;   // the same server told twice
        long now = System.currentTimeMillis();
        pregame = bw ? new Pregame(loc.mode(), loc.map(), now) : null;
        if (pregame != null && now - readyAt < 3_000) pregame.nextRound = now;   // Pregame already said it stays
        urgent.clear();
        lobbyAt = loc != null && loc.is("BEDWARS") && !loc.inGame() ? now : 0;
        tabAt = 0;
        askParty();
    }

    // ------------------------------------------------------------------ your party

    /** Your party (from Hypixel's Mod API) without you, asked on each server change; empty until it answers. */
    private Set<UUID> party = new HashSet<>();

    private void askParty() {
        ctx.hypixel().party().whenComplete((pt, err) -> ctx.scheduler().runOnClientThread(() -> {
            if (pt == null) return;   // no answer: keep the last one
            Set<UUID> mates = new HashSet<>(pt.members().keySet());
            UUID self = self();
            if (self != null) mates.remove(self);
            party = mates;
        }));
    }

    private UUID self() {
        prism.api.game.Player me = ctx.game().player();
        return me == null ? null : me.uuid();
    }

    /** Your party now, or someone you often party with: never warned about. */
    private boolean friendly(UUID id, long now) { return party.contains(id) || finder.regular(id, now); }

    // ------------------------------------------------------------------ Bed Wars lobbies

    /** Lobby tab list: first read this long after you join, then this often. */
    private static final long TAB_FIRST = 4_000, TAB_EVERY = 10_000;
    /** Aurora scans: at most one batch this often, each player once per {@link #SCAN_AGAIN}, at most {@link #SCAN_DAY} a day. */
    private static final long SCAN_GAP = 10_000, SCAN_AGAIN = 7L * 24 * 60 * 60_000;
    private static final int SCAN_DAY = 3_000;
    /** When you joined the Bed Wars lobby you're in (0: not in one), and when its tab was last read. */
    private long lobbyAt, tabAt, scanAt;
    private boolean scanBusy;
    /** Lobby players waiting for an Aurora scan: account -> name. */
    private final java.util.Map<UUID, String> toScan = new java.util.LinkedHashMap<>();
    /** Players scanned, with when (for {@link #SCAN_AGAIN}); today's count. Saved in scanned.json. */
    private final java.util.Map<UUID, Long> scanned = new java.util.HashMap<>();
    private int scanCount;
    private String scanDay = "";
    private boolean scanDirty;
    private Path scanFile;

    /**
     * In a Bed Wars lobby: listed snipers in the tab list are online in Bed Wars right now (status hiding
     * doesn't hide them here), and everyone else can be scanned on Aurora for sniper tags.
     */
    private void readLobby(long now) {
        if (lobbyAt == 0 || now - lobbyAt < TAB_FIRST || now - tabAt < TAB_EVERY) return;
        tabAt = now;
        List<TabEntry> tab;
        try {
            tab = ctx.game().tabList();
        } catch (RuntimeException e) {
            return;
        }
        UUID self = self();
        int seen = 0;
        for (TabEntry t : tab) {
            UUID id = t.uuid();
            String name = t.name();
            if (id == null || id.version() != 4 || id.equals(self) || name == null || !name.matches("\\w{1,16}")) continue;   // nicks and NPCs aren't v4
            Finder.Entry e = finder.get(id);
            if (e != null) {
                if (finder.sighted(e, name, now)) seen++;
                dirty = true;
            } else if (scanLobbies.get() && !party.contains(id)) {
                Long at = scanned.get(id);
                if (at == null || now - at >= SCAN_AGAIN) toScan.put(id, name);
            }
        }
        if (seen > 0) ctx.log().info("snipers: " + seen + " seen in your lobby");
    }

    // ------------------------------------------------------------------ the lobby feed

    /** Between asks (each waits on the server until a sniper leaves a lobby), after a failure, and while there's no feed. */
    private static final long LOBBIES_GAP = 1_000, LOBBIES_RETRY = 30_000, LOBBIES_NONE = 60_000;
    private long lobbiesTo, lobbiesAt;
    private boolean lobbiesBusy;

    /**
     * Prism's server hears from Luna's bots when a sniper on the shared list joins or leaves a Bed Wars lobby,
     * whatever their status setting. Those are online now, and one who just left may be queueing into your
     * game: they're checked before anyone else. Nothing about you or your own list is sent.
     */
    private void askLobbies(long now) {
        if (lobbiesBusy || now < lobbiesAt || !shared.usable()) return;
        lobbiesBusy = true;
        shared.get("/prism/lobbies?since=" + lobbiesTo).whenComplete((r, err) -> ctx.scheduler().runOnClientThread(() -> {
            lobbiesBusy = false;
            long t = System.currentTimeMillis();
            Object body = r != null && r.ok() ? Json.parse(r.body()) : null;
            Object players = Json.at(body, "players");
            if (!(players instanceof List)) {
                lobbiesAt = t + LOBBIES_RETRY;
                return;
            }
            lobbiesAt = t + (Boolean.TRUE.equals(Json.at(body, "live")) ? LOBBIES_GAP : LOBBIES_NONE);
            lobbiesTo = Json.num(body, "now", 0).longValue();
            for (Object p : (List<?>) players) {
                UUID id = uuid(Json.str(p, "uuid"));
                Finder.Entry e = id == null ? null : finder.get(id);
                boolean left = Boolean.TRUE.equals(Json.at(p, "left"));
                long at = t - Math.max(0, Json.num(p, "ago", 0).longValue());
                if (e == null) {
                    String tag = Json.str(p, "tag");
                    if (id == null || tag == null) continue;
                    if (left) cheaters.left(id, Json.str(p, "name"), tag, at);
                    else cheaters.back(id);
                    continue;
                }
                if (!finder.inLobby(e, Json.str(p, "name"), left, at)) continue;
                dirty = true;
                if (left) urgentFirst(id);
            }
        }));
    }

    private final Cheaters cheaters = new Cheaters();

    private void urgentFirst(UUID id) {
        List<UUID> rest = new ArrayList<>(urgent);
        urgent.clear();
        urgent.add(id);
        urgent.addAll(rest);
    }

    /** Sends the next batch of lobby players to Aurora (through Blacklist Tags); sniper tags go on the list. */
    private void scan(long now) {
        if (scanBusy || toScan.isEmpty() || now - scanAt < SCAN_GAP) return;
        if (!scanLobbies.get()) {
            toScan.clear();
            return;
        }
        String today = java.time.LocalDate.now().toString();
        if (!today.equals(scanDay)) {
            scanDay = today;
            scanCount = 0;
        }
        if (scanCount >= SCAN_DAY) {
            toScan.clear();
            return;
        }
        java.util.Map<UUID, String> part = new java.util.LinkedHashMap<>();
        for (java.util.Iterator<java.util.Map.Entry<UUID, String>> it = toScan.entrySet().iterator();
             it.hasNext() && part.size() < Math.min(TagsScan.MAX, SCAN_DAY - scanCount); ) {
            java.util.Map.Entry<UUID, String> e = it.next();
            it.remove();
            part.put(e.getKey(), e.getValue());
        }
        TagsScan ask = new TagsScan(new ArrayList<>(part.keySet()));
        ctx.events().post(ask);
        scanAt = now;
        if (!ask.taken()) {   // Blacklist Tags off, or Aurora not in use
            toScan.clear();
            return;
        }
        scanBusy = true;
        ask.answer().whenComplete((tagged, err) -> ctx.scheduler().runOnClientThread(() -> {
            scanBusy = false;
            if (tagged == null) return;   // failed: these players come up again next time they're seen
            long t = System.currentTimeMillis();
            for (UUID id : part.keySet()) scanned.put(id, t);
            scanCount += part.size();
            scanDirty = true;
            int added = 0;
            for (java.util.Map.Entry<UUID, List<String>> e : tagged.entrySet()) {
                Set<String> kept = new LinkedHashSet<>();
                for (String tag : e.getValue()) if (KEEP.contains(tag)) kept.add(tag);
                if (kept.isEmpty() || finder.get(e.getKey()) != null) continue;
                finder.add(e.getKey(), part.get(e.getKey()), Finder.AURORA + String.join(", ", kept), t, false);
                finder.sighted(finder.get(e.getKey()), null, t);   // in your lobby right now
                added++;
            }
            if (added > 0) {
                dirty = true;
                ctx.log().info("snipers: " + added + " new from a lobby scan");
            }
        }));
    }

    /** When Pregame last said a lobby stays: its word can come just before the new location does. */
    private long readyAt;

    /** Auto Dodge's word: check at once if the lobby stays, stop if it's left. */
    private void onPregame(PregameEvent e) {
        long now = System.currentTimeMillis();
        Pregame p = pregame;
        if (e.kind() == PregameEvent.Kind.DODGED) {
            if (p != null) p.started = p.noneSaid = true;   // leaving: no more lookups, no "none found"
            urgent.clear();
            return;
        }
        readyAt = now;
        if (p != null && p.rounds == 0) p.nextRound = now;
    }

    private void pregameRound(long now) {
        Pregame p = pregame;
        if (p == null || p.started || now < p.nextRound) return;
        p.rounds++;
        p.lastRound = now;
        p.nextRound = now + ROUND_EVERY;
        List<Finder.Entry> list = finder.candidates(now, p.mode);
        list.removeIf(e -> friendly(e.id, now));
        if (p.rounds == 1) {
            p.firstRoundAt = now;
            for (Finder.Entry e : list) p.firstRound.add(e.id);
        }
        for (Finder.Entry e : list) {
            if (p.alerted.contains(e.id)) continue;
            // after the first round, only those who could still queue in: in a lobby, or in your mode
            if (p.rounds > 1 && e.mode != null && !e.mode.equalsIgnoreCase(p.mode) && !e.mode.equalsIgnoreCase("LOBBY")) continue;
            urgent.add(e.id);   // shmeado gets to them before anyone else, a few seconds apart
        }
    }

    /** Pregame saw someone join your lobby: a sniper may have just queued in, so check again now. */
    void joined() {
        Pregame p = pregame;
        if (p == null || p.started || p.rounds == 0) return;   // the first round comes on its own
        long now = System.currentTimeMillis();
        if (now - p.lastRound >= JOIN_ROUND_GAP) p.nextRound = now;
        else p.nextRound = Math.min(p.nextRound, p.lastRound + JOIN_ROUND_GAP);
    }

    /** After a status answer in pregame: alert if they're on your mode and map. */
    private void checkPregame(Finder.Entry e, Pregame p) {
        if (p == null || p != pregame) return;
        p.answered.add(e.id);
        if (!Finder.inYourGame(e, p.mode, p.map, p.at) || friendly(e.id, System.currentTimeMillis()) || !p.alerted.add(e.id)) return;
        String where = Finder.mode(e.mode) + " · " + e.map;
        if (e.cheat != null) {
            cheaterAlert.alert().player(e.name).text("likely in your game")
                    .chat(Style.TAG + ctx.game().name(e.name) + Style.TEXT + " (" + e.cheat + ") is likely in your game " + Style.DIM + "(" + where + ")")
                    .hover(Style.VALUE + e.name + "\n" + Style.HOVER_RULE + "\n" + Style.TEXT + e.why + "\n" + Style.DIM + "Same mode and map as you")
                    .party(e.name + " (" + e.cheat + ") is likely in this game")
                    .send();
            return;
        }
        sniperAlert.alert().player(e.name).text("likely in your game")
                .chat(Style.TAG + ctx.game().name(e.name) + Style.TEXT + " is likely in your game " + Style.DIM + "(" + where + ")")
                .hover(Style.VALUE + e.name + "\n" + Style.HOVER_RULE + "\n" + Style.TEXT + (e.why == null ? "On your sniper list" : e.why)
                        + "\n" + Style.DIM + "Same mode and map as you")
                .party(e.name + " (sniper) is likely in this game")
                .send();
    }

    private void maybeSayNone(long now) {
        Pregame p = pregame;
        if (p == null || p.noneSaid || p.rounds == 0 || !sayNone.get()) return;
        boolean allIn = p.answered.containsAll(p.firstRound);
        if (!allIn && now - p.firstRoundAt < NONE_WAIT) return;
        p.noneSaid = true;
        if (p.started || timeLeft.getAsLong() < NONE_LATE) return;
        if (!p.alerted.isEmpty()) return;
        int checked = 0;
        for (UUID id : p.firstRound) if (p.answered.contains(id)) checked++;
        String hover = Style.TEXT + "Checked " + Style.NUMBER + checked + Style.TEXT + " likely online"
                + (checked < p.firstRound.size() ? ", " + Style.NUMBER + (p.firstRound.size() - checked) + Style.TEXT + " still waiting" : "")
                + "\n" + Style.NUMBER + finder.size() + Style.TEXT + " on your list";
        ctx.game().say(Style.GOOD + "No snipers found", hover);
    }

    // ------------------------------------------------------------------ status checks

    private void tick() {
        if (!on.get()) return;
        long now = System.currentTimeMillis();
        pregameRound(now);
        maybeSayNone(now);
        sync(urchins, now);
        sync(auroras, now);
        readLobby(now);
        scan(now);
        boolean onHypixel = ctx.hypixel().location() != null;   // checks only run while you play
        if (onHypixel) askLobbies(now);
        if (onHypixel && !shmeadoBusy && now - shmeadoAt >= SHMEADO_GAP && now >= shmeadoPausedUntil && shmeado.usable()) {
            Finder.Entry e = finder.next(now, urgent);
            if ((e == null || !urgent.contains(e.id)) && pregame != null && !pregame.started && cheatersToo.get()) {
                Finder.Entry c = cheaters.next(now);   // after this pregame's snipers, before the routine checks
                if (c != null) e = c;
            }
            if (e != null) {
                urgent.remove(e.id);
                shmeadoBusy = true;
                shmeadoAt = now;
                ask(e, shmeado, "/player/online/" + plain(e.id) + "/", pregame);
            }
        }
        if (now - prunedAt > 60 * 60_000L) {
            prunedAt = now;
            if (finder.prune(now) > 0) dirty = true;
        }
        if (dirty && now - savedAt > SAVE_EVERY) save();   // in case the game crashes; mostly saved at world changes
        if (scanDirty && now - scanSavedAt > SAVE_EVERY) saveScanned();
    }

    private void ask(Finder.Entry e, Source src, String path, Pregame p) {
        src.get(path).whenComplete((r, err) -> ctx.scheduler().runOnClientThread(() -> answer(e, src, r, p)));
    }

    private void answer(Finder.Entry e, Source src, Reply r, Pregame p) {
        long now = System.currentTimeMillis();
        if (src == shmeado) shmeadoBusy = false;
        if (e.cheat == null && finder.get(e.id) != e) return;   // removed meanwhile
        Object session = r != null && r.ok() ? Json.obj(Json.parse(r.body()), "session") : null;
        if (session == null) {
            if (src == shmeado && r != null && r.status() == 429) shmeadoPausedUntil = now + SHMEADO_PAUSE;
            if (e.cheat != null) cheaters.failed(e, now, RETRY);
            else finder.failed(e, now, RETRY);
            return;
        }
        boolean online = Boolean.TRUE.equals(Json.at(session, "online"));
        finder.status(e, online, Json.str(session, "gameType"), Json.str(session, "mode"), Json.str(session, "map"), now);
        if (e.cheat == null) dirty = true;
        checkPregame(e, p);
    }

    private static String plain(UUID id) { return id.toString().replace("-", ""); }

    // ------------------------------------------------------------------ saving

    /** Before 0.47 Snipers was its own page, with its list in data/snipers: brought over once. */
    private void moveOldList() {
        try {
            Path old = ctx.dataFolder().resolveSibling("snipers").resolve("snipers.json");
            if (Files.exists(file) || !Files.exists(old)) return;
            Files.createDirectories(file.getParent());
            Files.move(old, file);
        } catch (IOException | RuntimeException e) {
            ctx.log().warn("couldn't bring over the old sniper list: " + e.getMessage());
        }
    }

    private void load() {
        try {
            if (!Files.exists(file)) return;
            Object saved = Json.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            if (saved instanceof List) {   // before 0.46: just the list
                finder.load(saved);
                return;
            }
            finder.load(Json.at(saved, "players"));
            finder.loadMates(Json.at(saved, "mates"), System.currentTimeMillis());
            urchins.to = Json.num(saved, "urchinTo", 0).longValue();
            auroras.to = Json.num(saved, "auroraTo", 0).longValue();
        } catch (IOException | RuntimeException e) {
            ctx.log().warn("couldn't read the sniper list: " + e.getMessage());
        }
    }

    /** The list is saved at world changes and on stop; the timer only catches long stays in one world. */
    private static final long SAVE_EVERY = 5 * 60_000L;

    private void save() {
        savedAt = System.currentTimeMillis();
        if (!dirty) return;
        dirty = false;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("snipers.json.tmp");
            java.util.Map<String, Object> all = new java.util.LinkedHashMap<>();
            all.put("urchinTo", urchins.to);
            all.put("auroraTo", auroras.to);
            all.put("players", finder.save());
            all.put("mates", finder.saveMates());
            Files.write(tmp, Json.write(all).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            ctx.log().warn("couldn't save the sniper list: " + e.getMessage());
        }
    }

    private long scanSavedAt;

    /** Who lobby scans already asked about (each once a week), and today's count. */
    private void loadScanned() {
        try {
            if (!Files.exists(scanFile)) return;
            Object saved = Json.parse(new String(Files.readAllBytes(scanFile), StandardCharsets.UTF_8));
            scanDay = String.valueOf(Json.str(saved, "day") == null ? "" : Json.str(saved, "day"));
            scanCount = Json.num(saved, "count", 0).intValue();
            Object players = Json.at(saved, "players");
            long now = System.currentTimeMillis();
            if (players instanceof java.util.Map) {
                for (java.util.Map.Entry<?, ?> e : ((java.util.Map<?, ?>) players).entrySet()) {
                    UUID id = uuid(String.valueOf(e.getKey()));
                    long at = e.getValue() instanceof Number ? ((Number) e.getValue()).longValue() * 60_000 : 0;   // saved in minutes
                    if (id != null && now - at < SCAN_AGAIN) scanned.put(id, at);
                }
            }
        } catch (IOException | RuntimeException e) {
            ctx.log().warn("couldn't read the lobby scan list: " + e.getMessage());
        }
    }

    private void saveScanned() {
        scanSavedAt = System.currentTimeMillis();
        if (!scanDirty) return;
        scanDirty = false;
        long now = System.currentTimeMillis();
        scanned.values().removeIf(at -> now - at >= SCAN_AGAIN);
        java.util.Map<String, Object> players = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<UUID, Long> e : scanned.entrySet()) players.put(plain(e.getKey()), e.getValue() / 60_000);
        java.util.Map<String, Object> all = new java.util.LinkedHashMap<>();
        all.put("day", scanDay);
        all.put("count", scanCount);
        all.put("players", players);
        try {
            Files.createDirectories(scanFile.getParent());
            Path tmp = scanFile.resolveSibling("scanned.json.tmp");
            Files.write(tmp, Json.write(all).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, scanFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            ctx.log().warn("couldn't save the lobby scan list: " + e.getMessage());
        }
    }
}
