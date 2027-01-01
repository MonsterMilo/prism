package prism.builtin.tags;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.command.CommandCall;
import prism.api.command.CommandException;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.nicks.NickNamedEvent;
import prism.api.tags.PlayerTaggedEvent;
import prism.api.tags.TagsRequest;
import prism.api.tags.TagsScan;
import prism.api.game.Sidebar;
import prism.api.game.TabEntry;
import prism.api.hypixel.Location;
import prism.api.json.Json;
import prism.api.nametag.NametagLine;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.source.Reply;
import prism.api.source.Source;
import prism.api.tab.TabIcon;

/**
 * Blacklist Tags: who in your game is on a blacklist (Urchin, Aurora, Tricklist, Xadia, Antisniper..., each with
 * the player's own key). Icons after their name in tab and above it, an alert per tagged player,
 * a sniper score that shades rows red, and /tag to report a sniper to Urchin. Only real accounts
 * are looked up (not nicks or NPCs), each once per session, and only in games.
 */
public final class TagsPlugin implements Plugin {
    /** Orange from here, dark orange from {@link #DARK}. */
    static final int RED = 50, DARK = 150;
    /** The row shades in tab (see-through, so the text stays readable). */
    static final int RED_ROW = 0x70FF8A1F, DARK_ROW = 0x90B34700;   // orange, so it doesn't compete with red stat cells
    /** A lookup that failed is tried again after this long. */
    private static final long RETRY = 2 * 60_000L;
    private static final int BATCH = 100, TRICK_BATCH = 16;
    /** TrickAPI's basic keys get 30 calls in 5 minutes with a cooldown: one call at most every 12 s. */
    private static final long TRICK_GAP = 12_000;
    /** TrickAPI's turns (one per 10 s) are shared with Nicks: Tags waits for at most the next one. */
    private static final long TRICK_TURN = 10_500;

    private PluginContext ctx;
    private Setting<Boolean> icons, above, score, verified, dcStart;
    private Source urchin, aurora, tricklist, xadia, zumo, aubrey, winstreak, caramel, antisniper, hypixel;
    private Setting<List<String>> mine;

    private volatile Map<String, Object[]> customCache = java.util.Collections.emptyMap();

    /** The player's own blacklists (Cubelify-style URLs): source id -> {source, URL path}. */
    private Map<String, Object[]> customs() { return customCache; }

    private void loadCustoms() {
        Map<String, Object[]> out = new java.util.LinkedHashMap<>();
        for (String url : mine == null ? java.util.Collections.<String>emptyList() : mine.get()) {
            try {
                Source s = ctx.sources().custom(url, "Blacklist tags");
                out.put(s.id(), new Object[] {s, prism.api.source.Sources.path(url)});
            } catch (RuntimeException e) {
                // a URL Prism turned down: its row says so
            }
        }
        customCache = out;
    }

    /** Every blacklist's id: the built-in ones, then the player's own. */
    private List<String> allLists() {
        List<String> all = new ArrayList<>(java.util.Arrays.asList(LISTS));
        all.addAll(customs().keySet());
        return all;
    }

    /** A custom URL's path for one player: {uuid}/{id} dashed, {name} as in tab (Cubelify's {{...}} too). */
    private String fill(String path, UUID id) {
        String name = nameOf(id);
        String dashed = id.toString(), n = name == null ? "" : name;
        return path.replace("{{uuid}}", dashed).replace("{{id}}", dashed).replace("{{name}}", n)
                .replace("{uuid}", dashed).replace("{id}", dashed).replace("{name}", n);
    }
    /** The blacklists, in the order their tags show. */
    private static final String[] LISTS = {"urchin", "aurora", "tricklist", "xadia", "zumo", "aubrey", "winstreak", "caramel", "antisniper"};
    private static final String NOTCH = "069a79f444e94726a5befca90e38aaf5";
    private AlertKind tagged;
    private NametagLine tagLine;
    private volatile boolean stopped;

    /** What each source said about each player this session (source id -> player -> tags). */
    private final Map<String, Map<UUID, List<Tag>>> found = new ConcurrentHashMap<>();
    /** When each blacklist's answer about a player came. */
    private final Map<String, Map<UUID, Long>> foundAt = new ConcurrentHashMap<>();
    /** How long a tagged player's tags are kept (also after a restart); untagged players are asked again next game. */
    private static final long KEEP_TAGS = 2 * 60 * 60_000L;
    private Path cacheFile;
    private boolean cacheDirty;
    /** When each source was last asked about a player (to ask once, and retry failures later). */
    private final Map<String, Map<UUID, Long>> asked = new ConcurrentHashMap<>();
    /** The extra score from a player's Hypixel stats (new account, disconnects...), once known. */
    private final Map<UUID, Integer> statPoints = new ConcurrentHashMap<>();
    /** Where a player's stat points came from, for /score. */
    private final Map<UUID, Map<String, Integer>> statSigns = new ConcurrentHashMap<>();
    /** Players' {final deaths, disconnects} from Hypixel, once known. */
    private final Map<UUID, int[]> finals = new ConcurrentHashMap<>();
    /** When this game started, until risky players' disconnects are told (0: nothing to tell). */
    private long startAt;
    /** The longest the game-start line waits for lookups. */
    private static final long START_WAIT = 12_000;
    private static final String START_LINE = "Protect your bed and destroy the enemy beds.";
    /** A share of disconnects (%) shown at game start even when the player isn't risky (normal is 10-15%). */
    private static final double DC_SHOWN = 15;
    /** Players already alerted about in this game. */
    private final Set<UUID> told = ConcurrentHashMap.newKeySet();
    /** Players already shared with other plugins in this game (PlayerTaggedEvent), with the score they had then. */
    private final Map<UUID, Integer> shared = new ConcurrentHashMap<>();
    private final Set<UUID> labelled = new HashSet<>();
    /** Nicks that Nicks named this server: tab UUID -> real account, and the account's name. */
    private final Map<UUID, UUID> named = new ConcurrentHashMap<>();
    private final Map<UUID, String> realNames = new ConcurrentHashMap<>();
    private long trickAt;
    /** Players asked about by other plugins (TagsRequest): account -> name, until the next server. */
    private final Map<UUID, String> extra = new ConcurrentHashMap<>();
    /** Real players seen in your games, by lower-case name, so /tag still finds who left. Client thread. */
    private final Map<String, Seen> recent = new java.util.HashMap<>();
    /** How long /tag finds a player after they were last in your game. */
    private static final long KEEP_RECENT = 2 * 60 * 60_000L;

    private static final class Seen {
        final UUID id;
        final long at;
        Seen(UUID id, long at) { this.id = id; this.at = at; }
    }
    /** Requests waiting for their answer, with when they give up waiting. Client thread. */
    private final List<Object[]> waiting = new ArrayList<>();
    /** Goes up on every server change: an answer asked for on an older server isn't shared. Client thread. */
    private int here;
    /** The longest a request waits for every blacklist. */
    private static final long ASK_WAIT = 5000;

    /** Lookups kept before they're all forgotten at the next server (each is asked again when seen). */
    private static final int KEEP = 20_000;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        urchin = ctx.sources().source("urchin", "Urchin", "Blacklist tags", "api.urchin.gg")
                .key("X-API-Key").test("/v3/player/tags?name=Notch");
        aurora = ctx.sources().source("aurora", "Aurora", "Blacklist tags", "api.bordic.xyz").key("?key").optionalKey();
        tricklist = ctx.sources().source("tricklist", "TrickAPI", "Blacklist tags", "trickapi.duckdns.org")
                .key("API-Key").test("/api/tricklist/view-tags?search=Notch").spacing(TRICK_TURN);
        xadia = ctx.sources().source("xadia", "Xadia", "Blacklist tags", "xadia.club").key("?key").test("/v1/key");
        zumo = ctx.sources().source("zumo", "Zumo", "Blacklist tags", "zed.fusion.ac").key("API-Key").test("/blacklist/tags/" + NOTCH);
        aubrey = ctx.sources().source("aubrey", "Aubrey", "Blacklist tags", "crash.rip").key("X-API-Key").test("/api/blacklist?uuid=" + NOTCH);
        winstreak = ctx.sources().source("winstreak", "Winstreak", "Blacklist tags", "api.winstreak.ws").key("?key")
                .test("/v1/player/blacklist/tags?player=" + NOTCH);
        caramel = ctx.sources().source("caramel", "Caramel", "Blacklist tags", "foo.aurevelle.men").key("{key}")
                .test("/api/v1/{key}/cubelify?id=" + dashed(NOTCH));
        antisniper = ctx.sources().source("antisniper", "Antisniper", "Blacklist tags", "api.antisniper.net").key("Apikey")
                .test("/v2/blacklist?player=" + NOTCH);
        hypixel = ctx.sources().hypixel();
        cacheFile = ctx.dataFolder().resolve("tags-cache.json");
        loadCache();

        Section gen = ctx.settings().section("general", "General");
        icons = gen.toggle("icons", "Icons in tab", true).describe("A tag's icon after their name");
        above = gen.toggle("above", "Letters above names", false).describe("A tag's letters over their head, like S for Sniper");
        score = gen.toggle("score", "Sniper score", true).describe("Tints risky players' rows in tab");
        verified = gen.toggle("verified", "Checked tags only", false).describe("Leaves out automatic and unconfirmed tags");
        dcStart = gen.toggle("dcstart", "Disconnects at game start", false).describe("Says which risky players often disconnect");
        Section src = ctx.settings().section("sources", "Blacklists").describe("All but Aurora need your own key");
        src.source(urchin);
        src.source(aurora);
        src.source(tricklist);
        src.source(xadia);
        src.source(zumo);
        src.source(aubrey);
        src.source(winstreak);
        src.source(caramel);
        src.source(antisniper);
        mine = src.customSources("custom", "Your sources", "Blacklist tags", "{uuid}", "{name}")
                .describe("A Cubelify-style URL with {uuid} or {name}, and {key}");
        src.fold();
        loadCustoms();
        mine.onChange(v -> loadCustoms());

        tagged = ctx.alerts().kind("tagged", "Tagged", 0xFFFF5555, Route.CARD, Route.CHAT).priority(5);   // before nick cards
        tagLine = ctx.nametags().line("tags");
        icons.onChange(v -> show());
        above.onChange(v -> show());
        score.onChange(v -> show());
        verified.onChange(v -> show());

        ctx.events().on(NickNamedEvent.class, e -> {
            named.put(e.nick(), e.account());
            realNames.put(e.account(), e.realName());
        });
        ctx.events().on(ChatReceiveEvent.class, e -> {
            if (e.type() != ChatReceiveEvent.Type.ACTION_BAR && e.message().trim().equals(START_LINE)) {
                startAt = dcStart.get() && hypixelOk() ? System.currentTimeMillis() : 0;
            }
        });
        ctx.events().on(TagsRequest.class, this::onRequest);
        ctx.events().on(TagsScan.class, this::onScan);
        ctx.events().on(LocationEvent.class, e -> {
            here++;
            extra.clear();
            forgetOld();
            long old = System.currentTimeMillis() - KEEP_RECENT;
            recent.values().removeIf(p -> p.at < old);
            startAt = 0;
            told.clear();
            shared.clear();
            named.clear();
            realNames.clear();
            if (asked.values().stream().mapToInt(Map::size).sum() > KEEP) {   // a long session: start over, not grow forever
                found.clear();
                foundAt.clear();
                asked.clear();
                statPoints.clear();
                statSigns.clear();
                finals.clear();
            }
            askParty();
        });
        askParty();
        ctx.scheduler().every(1000, this::refresh);
        ctx.commands().register(Command.builder("score")
                .description("Shows where a player's sniper score comes from")
                .usage("<player>")
                .executes(this::scoreCommand)
                .build());
        ctx.commands().register(Command.builder("tag")
                .description("Tags a player as a sniper on Urchin")
                .usage("<player> <reason>")
                .executes(this::tagCommand)
                .build());
    }

    @Override
    public void onDisable() {
        stopped = true;   // Prism takes the labels, colours and name tag line away itself
        for (Object[] w : waiting) ((TagsRequest) w[0]).answer().complete(new TagsRequest.Answer(new ArrayList<>(), "", 0));
        waiting.clear();
        saveCache();
    }

    // ------------------------------------------------------------------ looking players up

    /** Once a second on the client thread: ask about new players, then show what's known. */
    private void refresh() {
        if (stopped) return;
        long now = System.currentTimeMillis();
        List<UUID> lookups = new ArrayList<>(extra.keySet());
        if (!inGame()) {
            clear();
            ask(lookups, now);
            answerWaiting(now);
            return;
        }
        remember(now);
        List<UUID> players = players();
        for (UUID id : players) if (!extra.containsKey(id)) lookups.add(id);
        ask(lookups, now);
        show(players);
        answerWaiting(now);
        if (startAt > 0 && (now - startAt > START_WAIT || looked(players))) {
            startAt = 0;
            tellDisconnects(players);
        }
    }

    /** Asks every blacklist in use about the players it hasn't been asked about. */
    private void ask(List<UUID> players, long now) {
        if (players.isEmpty()) return;
        if (usable(urchin)) batch("urchin", players, now, BATCH, part -> urchin.post("/v3/players", body("uuids", part)), Tag::urchin);
        if (usable(aurora)) batch("aurora", players, now, BATCH, part -> aurora.post("/v3/player/blacklist", body("uuids", part)), Tag::aurora);
        if (usable(tricklist) && now - trickAt >= TRICK_GAP && tricklist.turnIn() <= TRICK_TURN) {   // takes the next free turn, shared with Nicks
            if (batch("tricklist", players, now, TRICK_BATCH, part -> tricklist.get("/api/tricklist/view-tags?search=" + join(part)),
                    Tag::tricklist)) trickAt = now;
        }
        if (usable(xadia)) {
            for (UUID id : due("xadia", players, now, Integer.MAX_VALUE)) {
                xadia.get("/v1/player/" + Tag.plain(id)).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
                    if (r.status() == 404) put("xadia", id, new ArrayList<>());
                    else if (r.ok()) put("xadia", id, Tag.xadia(parse(r, "Xadia")));
                    else failed("xadia", id, r, "Xadia");
                }));
            }
        }
        if (usable(aubrey)) batch("aubrey", players, now, BATCH, part -> aubrey.post("/api/blacklist/batch", body("uuids", part)), Tag::aubrey);
        each(zumo, "Zumo", players, now, id -> "/blacklist/tags/" + Tag.plain(id), Tag::zumo);
        each(winstreak, "Winstreak", players, now, id -> "/v1/player/blacklist/tags?player=" + Tag.plain(id), Tag::winstreak);
        each(antisniper, "Antisniper", players, now, id -> "/v2/blacklist?player=" + Tag.plain(id), Tag::antisniper);
        each(caramel, "Caramel", players, now, id -> "/api/v1/{key}/cubelify?id=" + id, b -> Tag.cubelify("Caramel", b));
        for (Object[] c : customs().values()) {
            Source cs = (Source) c[0];
            String path = (String) c[1];
            each(cs, cs.label(), players, now, id -> fill(path, id), b -> Tag.cubelify(cs.label(), b));
        }
        if (score.get() && hypixelOk()) {
            for (UUID id : due("hypixel", players, now, Integer.MAX_VALUE)) {
                hypixel.get("/v2/player?uuid=" + Tag.plain(id)).thenAccept(r -> {
                    if (!r.ok()) return;   // asked again in a while
                    Object player;
                    try {   // parsed here, off the client thread: a whole player is big
                        player = Json.at(Json.parse(r.body()), "player");
                    } catch (RuntimeException ex) {
                        ctx.log().warn("bad reply from Hypixel: " + ex.getMessage());
                        return;
                    }
                    Map<String, Integer> signs = Score.signs(player, System.currentTimeMillis());
                    int points = 0;
                    for (int v : signs.values()) points += v;
                    int total = points;
                    int[] f = Score.finals(player instanceof Map ? Json.obj(player, "stats.Bedwars") : null);
                    ctx.scheduler().runOnClientThread(() -> {
                        statPoints.put(id, total);
                        statSigns.put(id, signs);
                        if (f != null) finals.put(id, f);
                        put("hypixel", id, new ArrayList<>());
                    });
                });
            }
        }
    }

    // ------------------------------------------------------------------ other plugins asking (TagsRequest)

    private void onRequest(TagsRequest e) {
        if (stopped) return;
        e.take();
        extra.put(e.account(), e.name());
        waiting.add(new Object[] {e, System.currentTimeMillis() + ASK_WAIT, here});
        refresh();
    }

    /** Another plugin asks which of some players Aurora tags (lobby players for the sniper finder): Aurora only. */
    private void onScan(TagsScan e) {
        if (stopped || !usable(aurora)) return;
        e.take();
        List<UUID> part = e.accounts();
        aurora.post("/v3/player/blacklist", body("uuids", part)).whenComplete((r, err) -> ctx.scheduler().runOnClientThread(() -> {
            Object body = r != null && r.ok() ? parse(r, "Aurora") : null;
            if (body == null) {
                if (r != null && !r.ok()) failed("aurora", part.get(0), r, "Aurora");
                e.answer().complete(null);
                return;
            }
            Map<UUID, List<String>> out = new LinkedHashMap<>();
            for (Map.Entry<UUID, List<Tag>> t : Tag.aurora(body, part).entrySet()) {
                if (t.getValue().isEmpty()) continue;
                List<String> types = new ArrayList<>();
                for (Tag tag : t.getValue()) if (!types.contains(tag.type)) types.add(tag.type);
                out.put(t.getKey(), types);
            }
            e.answer().complete(out);
        }));
    }

    /** Every blacklist in use (and Hypixel, for the score) answered about this player. */
    private boolean answered(UUID id) {
        for (String s : allLists()) {
            if (!usable(list(s))) continue;
            Map<UUID, List<Tag>> m = found.get(s);
            if (m == null || !m.containsKey(id)) return false;
        }
        if (score.get() && hypixelOk()) {
            Map<UUID, List<Tag>> m = found.get("hypixel");
            if (m == null || !m.containsKey(id)) return false;
        }
        return true;
    }

    private void answerWaiting(long now) {
        for (java.util.Iterator<Object[]> it = waiting.iterator(); it.hasNext(); ) {
            Object[] w = it.next();
            TagsRequest r = (TagsRequest) w[0];
            if (!answered(r.account()) && now < (Long) w[1]) continue;
            it.remove();
            List<Tag> tags = tagsOf(r.account());
            int points = Score.points(tags) + statPoints.getOrDefault(r.account(), 0);
            List<String> shown = new ArrayList<>();
            StringBuilder hover = new StringBuilder();
            Set<String> seen = new HashSet<>();
            for (Tag t : tags) {
                if (!seen.add(t.type + t.source + t.reason)) continue;
                String tag = t.color + t.type + " §8(" + t.source + ")";
                if (hover.length() > 0) hover.append("\n\n");
                hover.append(tag);
                String why = t.reason.trim().isEmpty() ? "No reason given" : Character.toUpperCase(t.reason.trim().charAt(0)) + t.reason.trim().substring(1);
                for (String l : wrap(why, HOVER_WIDTH)) hover.append('\n').append(t.reason.trim().isEmpty() ? "§8" : "§7").append(l);
                if (!shown.contains(tag)) shown.add(tag);
            }
            // someone in your pregame lobby: other plugins (auto dodge, the sniper finder) hear about them now
            // (not your party, and not someone from the server you just left)
            Set<UUID> mates = party;
            boolean mate = mates != null && mates.contains(r.account());
            if (inGame() && !mate && (Integer) w[2] == here && (!tags.isEmpty() || points >= RED)) share(r.account(), tags, points);
            r.answer().complete(new TagsRequest.Answer(shown, hover.toString(), points));
        }
    }

    /** One request per player (a source without batches); 404 means no tags. */
    private void each(Source src, String label, List<UUID> players, long now,
                      java.util.function.Function<UUID, String> path, java.util.function.Function<Object, List<Tag>> read) {
        if (!usable(src)) return;
        for (UUID id : due(src.id(), players, now, Integer.MAX_VALUE)) {
            src.get(path.apply(id)).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
                if (r.status() == 404) put(src.id(), id, new ArrayList<>());
                else if (!r.ok()) failed(src.id(), id, r, label);
                else {
                    Object body = parse(r, label);
                    if (body != null) put(src.id(), id, read.apply(body));
                }
            }));
        }
    }

    private static String dashed(String plain) {
        return plain.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5");
    }

    private Source list(String id) {
        switch (id) {
            case "urchin": return urchin;
            case "aurora": return aurora;
            case "tricklist": return tricklist;
            case "xadia": return xadia;
            case "zumo": return zumo;
            case "aubrey": return aubrey;
            case "winstreak": return winstreak;
            case "caramel": return caramel;
            case "antisniper": return antisniper;
            default: {
                Object[] c = customs().get(id);
                return c == null ? caramel : (Source) c[0];
            }
        }
    }

    /** Every player looked up by Hypixel and each blacklist in use. */
    private boolean looked(List<UUID> players) {
        if (players.isEmpty()) return false;
        List<String> all = allLists();
        all.add(0, "hypixel");
        for (String s : all) {
            if (!s.equals("hypixel") && !usable(list(s))) continue;
            Map<UUID, List<Tag>> m = found.get(s);
            for (UUID id : players) if (m == null || !m.containsKey(id)) return false;
        }
        return true;
    }

    /** At the start of a game: the share of final deaths that are disconnects, for each risky player and anyone leaving 15%+ of games. */
    private void tellDisconnects(List<UUID> players) {
        List<String> parts = new ArrayList<>(), hover = new ArrayList<>();
        for (UUID account : players) {
            int[] f = finals.get(account);
            boolean risky = Score.points(tagsOf(account)) + statPoints.getOrDefault(account, 0) >= RED;
            boolean leaves = f != null && f[0] >= 20 && f[1] * 100.0 / f[0] >= DC_SHOWN;
            if (!risky && !leaves) continue;
            String name = shown(account);
            if (name == null) continue;
            if (f == null || f[0] == 0) {
                parts.add(name + " §8?");
                hover.add(name + "§7: no disconnect data");
                continue;
            }
            int pct = (int) Math.round(f[1] * 100.0 / f[0]), pts = Score.disconnects(f);
            parts.add(name + " §e" + pct + "%" + (pts > 0 ? " §8(+" + pts + ")" : ""));
            hover.add(name + "§7: §e" + f[1] + " §7of §f" + f[0] + " §7final deaths" + (pts > 0 ? " §8(+" + pts + " score)" : ""));
        }
        if (parts.isEmpty()) return;
        hover.add(0, "§dDisconnects\n" + Style.HOVER_RULE);
        ctx.game().say("Disconnects" + Style.SEP + String.join("§7, ", parts), String.join("\n", hover));
    }

    private static boolean usable(Source s) { return s.usable(); }

    /** Hypixel can answer: a key that it hasn't refused, and the source on. */
    private boolean hypixelOk() { return hypixel.usable() && !hypixel.keyRefused(); }

    /** Players the source hasn't been asked about yet (or whose lookup failed a while ago), at most `max`. */
    private List<UUID> due(String source, List<UUID> players, long now, int max) {
        Map<UUID, Long> when = asked.computeIfAbsent(source, k -> new ConcurrentHashMap<>());
        List<UUID> out = new ArrayList<>();
        for (UUID id : players) {
            if (out.size() >= max) break;
            Long at = when.get(id);
            if (at != null && (found.getOrDefault(source, java.util.Collections.emptyMap()).containsKey(id) || now - at < RETRY)) continue;
            when.put(id, now);
            out.add(id);
        }
        return out;
    }

    /** One request for many players. True if one was sent. */
    private boolean batch(String source, List<UUID> players, long now, int max,
                          java.util.function.Function<List<UUID>, java.util.concurrent.CompletableFuture<Reply>> ask,
                          BiFunction<Object, List<UUID>, Map<UUID, List<Tag>>> read) {
        List<UUID> part = due(source, players, now, max);
        if (part.isEmpty()) return false;
        String label = Character.toUpperCase(source.charAt(0)) + source.substring(1);
        ask.apply(part).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
            if (!r.ok()) {
                for (UUID id : part) failed(source, id, r, label);
                return;
            }
            Object body = parse(r, label);
            if (body == null) return;
            for (Map.Entry<UUID, List<Tag>> e : read.apply(body, part).entrySet()) put(source, e.getKey(), e.getValue());
        }));
        return true;
    }

    private void put(String source, UUID id, List<Tag> tags) {
        if (stopped) return;
        found.computeIfAbsent(source, k -> new ConcurrentHashMap<>()).put(id, tags);
        foundAt.computeIfAbsent(source, k -> new ConcurrentHashMap<>()).put(id, System.currentTimeMillis());
        if (!tags.isEmpty()) cacheDirty = true;
    }

    // ------------------------------------------------------------------ keeping tags between games

    /** At each new server: untagged players are asked again, and tags older than two hours too. */
    private void forgetOld() {
        long now = System.currentTimeMillis();
        for (String s : allLists()) {
            Map<UUID, List<Tag>> f = found.get(s);
            Map<UUID, Long> at = foundAt.get(s), a = asked.get(s);
            if (f == null) continue;
            for (UUID id : new ArrayList<>(f.keySet())) {
                Long when = at == null ? null : at.get(id);
                List<Tag> tags = f.get(id);
                if (tags == null || tags.isEmpty() || when == null || now - when > KEEP_TAGS) {
                    f.remove(id);
                    if (at != null) at.remove(id);
                    if (a != null) a.remove(id);
                    if (tags != null && !tags.isEmpty()) cacheDirty = true;
                }
            }
        }
        if (cacheDirty) saveCache();
    }

    /** Tagged players' tags from earlier, if under two hours old. */
    private void loadCache() {
        try {
            if (!Files.exists(cacheFile)) return;
            Object root = Json.parse(new String(Files.readAllBytes(cacheFile), StandardCharsets.UTF_8));
            long now = System.currentTimeMillis();
            Map<String, Object> lists = Json.obj(root, "lists");
            if (lists == null) return;
            for (String s : lists.keySet()) {
                if (!java.util.Arrays.asList(LISTS).contains(s) && !s.startsWith("my-")) continue;
                Map<String, Object> players = Json.obj(lists, s);
                if (players == null) continue;
                for (Map.Entry<String, Object> e : players.entrySet()) {
                    long at = Json.num(e.getValue(), "at", 0).longValue();
                    if (now - at > KEEP_TAGS || at > now) continue;
                    UUID id;
                    try {
                        id = UUID.fromString(e.getKey());
                    } catch (IllegalArgumentException bad) {
                        continue;
                    }
                    List<Tag> tags = new ArrayList<>();
                    Object list = Json.at(e.getValue(), "tags");
                    if (list instanceof List) for (Object t : (List<?>) list) {
                        String type = Json.str(t, "type"), icon = Json.str(t, "icon"), color = Json.str(t, "color"), source = Json.str(t, "source");
                        if (type == null || icon == null || color == null || source == null) continue;
                        tags.add(new Tag(source, type, icon, color, Json.num(t, "points", 0).intValue(), Json.str(t, "reason"),
                                Boolean.TRUE.equals(Json.at(t, "checked")),
                                Json.str(t, "picture") == null ? null : TabIcon.of(Json.str(t, "picture"), Json.num(t, "rgb", 0xAAAAAA).intValue())));
                    }
                    if (tags.isEmpty()) continue;
                    found.computeIfAbsent(s, k -> new ConcurrentHashMap<>()).put(id, tags);
                    foundAt.computeIfAbsent(s, k -> new ConcurrentHashMap<>()).put(id, at);
                }
            }
        } catch (IOException | RuntimeException e) {
            ctx.log().warn("couldn't read saved tags: " + e.getMessage());
        }
    }

    private void saveCache() {
        cacheDirty = false;
        long now = System.currentTimeMillis();
        Map<String, Object> lists = new LinkedHashMap<>();
        for (String s : allLists()) {
            Map<UUID, List<Tag>> f = found.get(s);
            Map<UUID, Long> at = foundAt.get(s);
            if (f == null || at == null) continue;
            Map<String, Object> players = new LinkedHashMap<>();
            for (Map.Entry<UUID, List<Tag>> e : f.entrySet()) {
                Long when = at.get(e.getKey());
                if (e.getValue().isEmpty() || when == null || now - when > KEEP_TAGS) continue;
                List<Object> tags = new ArrayList<>();
                for (Tag t : e.getValue()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("source", t.source);
                    m.put("type", t.type);
                    m.put("icon", t.icon);
                    m.put("color", t.color);
                    m.put("picture", t.picture.name());
                    m.put("rgb", t.picture.rgb());
                    m.put("points", t.points);
                    m.put("reason", t.reason);
                    m.put("checked", t.checked);
                    tags.add(m);
                }
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("at", when);
                p.put("tags", tags);
                players.put(e.getKey().toString(), p);
            }
            if (!players.isEmpty()) lists.put(s, players);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("lists", lists);
        try {
            Files.createDirectories(cacheFile.getParent());
            Path tmp = cacheFile.resolveSibling("tags-cache.json.tmp");
            Files.write(tmp, Json.write(root).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            ctx.log().warn("couldn't save tags: " + e.getMessage());
        }
    }

    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    /** A failed lookup: tried again in a while; the reason logged once per source. */
    private void failed(String source, UUID id, Reply r, String label) {
        String why = r.error().isEmpty() ? "HTTP " + r.status() : r.error();
        if (warned.add(source + why)) ctx.log().info(label + ": " + why);
    }

    private Object parse(Reply r, String label) {
        try {
            return Json.parse(r.body());
        } catch (RuntimeException e) {
            if (warned.add(label + "unreadable")) ctx.log().warn(label + " sent an answer that couldn't be read");
            return null;
        }
    }

    private static String body(String key, List<UUID> ids) {
        List<Object> list = new ArrayList<>();
        for (UUID id : ids) list.add(Tag.plain(id));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, list);
        return Json.write(m);
    }

    private static String join(List<UUID> ids) {
        StringBuilder sb = new StringBuilder();
        for (UUID id : ids) sb.append(sb.length() == 0 ? "" : ",").append(Tag.plain(id));
        return sb.toString();
    }

    // ------------------------------------------------------------------ showing them

    private void show() {
        ctx.scheduler().runOnClientThread(() -> {
            if (!stopped && inGame()) {
                show(players());
            }
        });
    }

    /** Your party (from Hypixel's Mod API), asked on each server change; null until it answers. */
    private volatile Set<UUID> party;

    private void askParty() {
        party = null;
        ctx.hypixel().party().whenComplete((p, err) -> party = p == null ? new HashSet<>() : new HashSet<>(p.members().keySet()));
    }

    /** Real players in the tab list (nicks and NPCs aren't real accounts, unless Nicks named them), without you and your party. */
    private List<UUID> players() {
        List<UUID> out = new ArrayList<>();
        Set<UUID> mates = party;
        if (mates == null) return out;   // your party first, so they're never looked up
        prism.api.game.Player me = ctx.game().player();
        UUID self = me == null ? null : me.uuid();
        for (TabEntry e : ctx.game().tabList()) {
            UUID id = e.uuid();
            if (id != null && id.version() != 4) id = named.get(id);   // a named nick: their real account
            if (id != null && !id.equals(self) && !mates.contains(id)) out.add(id);
        }
        return out;
    }

    /** A player's tags from every source, in source order (Urchin first). */
    List<Tag> tagsOf(UUID id) {
        List<Tag> out = new ArrayList<>();
        boolean onlyChecked = verified.get();
        for (String s : allLists()) {
            Map<UUID, List<Tag>> m = found.get(s);
            List<Tag> l = m == null ? null : m.get(id);
            if (l != null) for (Tag t : l) if (t.checked || !onlyChecked) out.add(t);
        }
        return out;
    }

    /** The tab row a player shows on: a named nick's row for their real account. */
    private UUID row(UUID account) {
        for (Map.Entry<UUID, UUID> e : named.entrySet()) if (e.getValue().equals(account)) return e.getKey();
        return account;
    }

    private void show(List<UUID> players) {
        Set<UUID> now = new HashSet<>();
        for (UUID account : players) {
            UUID id = row(account);
            List<Tag> tags = tagsOf(account);
            StringBuilder line = new StringBuilder();
            Set<String> seen = new HashSet<>();
            for (Tag t : tags) if (seen.add(t.icon)) line.append(line.length() == 0 ? "" : " ").append(t.color).append(t.icon);
            String text = line.length() == 0 ? null : line.toString();
            ctx.tab().icons(id, icons.get() ? pictures(tags) : new TabIcon[0]);
            tagLine.set(id, above.get() ? text : null);
            int points = Score.points(tags) + statPoints.getOrDefault(account, 0);
            ctx.tab().rowColor(id, !score.get() ? 0 : points >= DARK ? DARK_ROW : points >= RED ? RED_ROW : 0);
            if (text != null || points >= RED) now.add(id);
            if (!tags.isEmpty() && told.add(account)) alert(account, tags);
            if (!tags.isEmpty() || points >= RED) share(account, tags, points);
        }
        for (UUID id : labelled) {
            if (now.contains(id)) continue;
            ctx.tab().icons(id);
            ctx.tab().rowColor(id, 0);
            tagLine.set(id, null);
        }
        labelled.clear();
        labelled.addAll(now);
    }

    /** Tells other plugins (the sniper finder) about a risky player: once per game, again if their score rises. */
    private void share(UUID account, List<Tag> tags, int points) {
        Integer before = shared.get(account);
        if (before != null && before >= points) return;
        String name = nameOf(account);
        if (name == null) return;
        shared.put(account, points);
        List<String> types = new ArrayList<>();
        for (Tag t : tags) types.add(t.type);
        ctx.events().post(new PlayerTaggedEvent(account, name, points, statPoints.getOrDefault(account, 0), types));
    }

    private void alert(UUID id, List<Tag> tags) {
        String name = nameOf(id);
        if (name == null) return;
        StringBuilder text = new StringBuilder(), hover = new StringBuilder();
        Set<String> seen = new HashSet<>();
        for (Tag t : tags) {
            if (!seen.add(t.type + t.source + t.reason)) continue;
            String tag = t.color + t.type + " §8(" + t.source + ")";
            if (hover.length() > 0) hover.append("\n\n");
            hover.append(tag);
            String why = t.reason.trim().isEmpty() ? "No reason given" : Character.toUpperCase(t.reason.trim().charAt(0)) + t.reason.trim().substring(1);
            for (String l : wrap(why, HOVER_WIDTH)) hover.append('\n').append(t.reason.trim().isEmpty() ? "§8" : "§7").append(l);
            if (text.indexOf(tag) >= 0) continue;   // two reasons for the same tag: one in the line
            if (text.length() > 0) text.append("§7, ");
            text.append(tag);
        }
        // party chat: every tag with all its sources, "Sniper (Urchin, Aurora), Cheater (Xadia)"
        Map<String, List<String>> bySource = new LinkedHashMap<>();
        for (Tag t : tags) {
            List<String> from = bySource.computeIfAbsent(t.type, k -> new ArrayList<>());
            if (!from.contains(t.source)) from.add(t.source);
        }
        StringBuilder party = new StringBuilder();
        for (Map.Entry<String, List<String>> e : bySource.entrySet()) {
            if (party.length() > 0) party.append(", ");
            party.append(e.getKey()).append(" (").append(String.join(", ", e.getValue())).append(')');
        }
        String who = shown(id);
        tagged.alert().player(name).text("is " + text).chat(Style.TAG + who + " §7is " + text)
                .hover(who + "\n" + Style.HOVER_RULE + "\n" + hover)
                .party(name + " is tagged: " + party).send();
    }

    /** A tag's reason fits a hover box this wide (characters). */
    private static final int HOVER_WIDTH = 40;

    /** {@code text} in lines of at most {@code width} characters, broken between words (a long word on its own). */
    static List<String> wrap(String text, int width) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.replaceAll("§.", "").trim().split("\\s+")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > width) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(word);
        }
        if (line.length() > 0) out.add(line.toString());
        if (out.size() > 6) {   // a reason that's an essay: its start
            out = new ArrayList<>(out.subList(0, 6));
            out.set(5, out.get(5) + "…");
        }
        return out;
    }

    /** Their name (the real one once denicked) in their team colour. */
    private String shown(UUID id) {
        String name = nameOf(id);
        if (name == null) return null;
        for (TabEntry e : ctx.game().tabList()) if (id.equals(e.uuid())) return ctx.game().name(e.name()).substring(0, 2) + name;
        return ctx.game().name(name);
    }

    private String nameOf(UUID id) {
        String asked = extra.get(id);
        if (asked != null && !asked.isEmpty()) return asked;
        String real = realNames.get(id);
        if (real != null && named.containsValue(id)) return real;
        for (TabEntry e : ctx.game().tabList()) if (id.equals(e.uuid())) return e.name();
        return null;
    }

    /** The tags' icons, each once; one Prism can't draw shows as its kind's. */
    private TabIcon[] pictures(List<Tag> tags) {
        Set<TabIcon> out = new java.util.LinkedHashSet<>();
        for (Tag t : tags) out.add(ctx.tab().hasIcon(t.picture.name()) ? t.picture : TabIcon.of(Tag.picture(t.source, t.type).name(), t.picture.rgb()));
        return out.toArray(new TabIcon[0]);
    }

    private void clear() {
        for (UUID id : labelled) {
            ctx.tab().icons(id);
            ctx.tab().rowColor(id, 0);
            tagLine.set(id, null);
        }
        labelled.clear();
    }

    /** In a game (not a lobby): from Hypixel's Mod API, or else the scoreboard. */
    private boolean inGame() {
        Location loc = ctx.hypixel().location();
        if (loc != null) return loc.inGame() && (loc.is("BEDWARS") || loc.is("DUELS") || loc.is("SKYWARS"));
        Sidebar side = ctx.game().sidebar();
        if (side == null || side.lobby()) return false;
        String title = side.title().replaceAll("§.", "").toUpperCase(Locale.ROOT);
        return title.contains("BED WARS") || title.contains("DUELS") || title.contains("SKYWARS");
    }

    // ------------------------------------------------------------------ /score

    private void scoreCommand(CommandCall call) throws CommandException {
        if (call.args().isEmpty()) throw CommandException.usage();
        String name = call.arg(0);
        UUID id = null;
        for (UUID p : players()) if (name.equalsIgnoreCase(nameOf(p))) id = p;
        if (id == null) throw new CommandException(name + " isn't in your game");
        List<String> parts = new ArrayList<>();
        int total = 0;
        for (Tag t : tagsOf(id)) {
            if (t.points == 0) continue;
            parts.add(t.color + t.type + " §7" + t.points + Style.source(t.source));
            total += t.points;
        }
        for (Map.Entry<String, Integer> e : statSigns.getOrDefault(id, java.util.Collections.<String, Integer>emptyMap()).entrySet()) {
            parts.add("§f" + e.getKey() + " §7" + e.getValue());
            total += e.getValue();
        }
        String colour = total >= DARK ? "§6" : total >= RED ? "§e" : "§a";
        call.reply(ctx.game().name(nameOf(id)) + Style.SEP + colour + total + " §7points" + (parts.isEmpty() ? " §8(nothing found)" : ""));
        for (String part : parts) call.reply("§8- " + part);
    }

    // ------------------------------------------------------------------ /tag

    /** Notes who's in this game. A nick takes its name over from a real player seen earlier. */
    private void remember(long now) {
        for (TabEntry e : ctx.game().tabList()) {
            if (e.name() == null || e.uuid() == null) continue;
            String key = e.name().toLowerCase(Locale.ROOT);
            if (e.uuid().version() == 4) recent.put(key, new Seen(e.uuid(), now));
            else recent.remove(key);
        }
    }

    /** The account of a real player in tab or seen in your recent games; null for a nick or a stranger. */
    private UUID realPlayer(String name) {
        for (TabEntry e : ctx.game().tabList()) {
            if (name.equalsIgnoreCase(e.name()) && e.uuid() != null) return e.uuid().version() == 4 ? e.uuid() : null;
        }
        Seen p = recent.get(name.toLowerCase(Locale.ROOT));
        return p == null || System.currentTimeMillis() - p.at > KEEP_RECENT ? null : p.id;
    }

    private void tagCommand(CommandCall call) throws CommandException {
        if (call.args().size() < 2) throw CommandException.usage();
        if (!urchin.hasKey()) throw new CommandException("Add your Urchin key in Sources and keys first");
        if (!urchin.enabled()) throw new CommandException("Urchin is turned off in Blacklist Tags");
        String name = call.arg(0);
        String reason = call.rawArgs().substring(call.rawArgs().indexOf(name) + name.length()).trim();
        UUID who = realPlayer(name);
        if (who == null) throw new CommandException(name + " isn't in your recent games, or is a nick");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "sniper");
        m.put("reason", reason);
        call.reply("Tagging " + ctx.game().name(name) + " §7as a sniper…");
        urchin.post("/v3/tags?uuid=" + Tag.plain(who), Json.write(m)).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
            if (r.status() == 200 || r.status() == 201) {
                Map<UUID, Long> a = asked.get("urchin");
                if (a != null) a.remove(who);
                Map<UUID, List<Tag>> f = found.get("urchin");
                if (f != null) f.remove(who);
                ctx.game().say("Tagged " + ctx.game().name(name) + " §7as a §cSniper" + Style.source("Urchin"));
            } else {
                String why = r.error();
                if (why.isEmpty()) {
                    try {
                        Object b = Json.parse(r.body());
                        why = Json.str(b, "detail") != null ? Json.str(b, "detail") : Json.str(b, "error") != null ? Json.str(b, "error") : "HTTP " + r.status();
                    } catch (RuntimeException e) {
                        why = "HTTP " + r.status();
                    }
                }
                ctx.game().say("§cCouldn't tag " + name + ": " + why);
            }
        }));
    }
}
