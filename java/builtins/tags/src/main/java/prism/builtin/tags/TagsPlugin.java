package prism.builtin.tags;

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
import prism.api.game.Sidebar;
import prism.api.game.TabEntry;
import prism.api.hypixel.Location;
import prism.api.json.Json;
import prism.api.nametag.NametagLine;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.source.Reply;
import prism.api.source.Source;

/**
 * Blacklist Tags: who in your game is on a blacklist (Urchin, Aurora, Tricklist, Xadia, each with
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

    private PluginContext ctx;
    private Setting<Boolean> icons, above, score, verified, dcStart;
    private Source urchin, aurora, tricklist, xadia, hypixel;
    private AlertKind tagged;
    private NametagLine tagLine;
    private volatile boolean stopped;

    /** What each source said about each player this session (source id -> player -> tags). */
    private final Map<String, Map<UUID, List<Tag>>> found = new ConcurrentHashMap<>();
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
    private final Set<UUID> labelled = new HashSet<>();
    /** Nicks that Nicks named this server: tab UUID -> real account, and the account's name. */
    private final Map<UUID, UUID> named = new ConcurrentHashMap<>();
    private final Map<UUID, String> realNames = new ConcurrentHashMap<>();
    private long trickAt;
    /** Lookups kept before they're all forgotten at the next server (each is asked again when seen). */
    private static final int KEEP = 20_000;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        urchin = ctx.sources().source("urchin", "Urchin", "Blacklist tags", "api.urchin.gg")
                .key("X-API-Key").test("/v3/player/tags?name=Notch");
        aurora = ctx.sources().source("aurora", "Aurora", "Blacklist tags", "api.bordic.xyz").key("?key").optionalKey();
        tricklist = ctx.sources().source("tricklist", "Tricklist", "Blacklist tags", "trickapi.duckdns.org")
                .key("API-Key").test("/api/tricklist/view-tags?search=Notch");
        xadia = ctx.sources().source("xadia", "Xadia", "Blacklist tags", "xadia.club").key("?key").test("/v1/key");
        hypixel = ctx.sources().hypixel();

        Section gen = ctx.settings().section("general", "General");
        icons = gen.toggle("icons", "Icons in tab", true).describe("A tag's icon after their name");
        above = gen.toggle("above", "Icons above names", false).describe("The same icons over their head");
        score = gen.toggle("score", "Sniper score", true).describe("Tints risky players' rows in tab: orange from 50, dark orange from 150");
        verified = gen.toggle("verified", "Checked tags only", false).describe("Leaves out automatic and unconfirmed tags");
        dcStart = gen.toggle("dcstart", "Disconnects at game start", false).describe("At game start, says which risky players often disconnect");
        Section src = ctx.settings().section("sources", "Blacklists").describe("Urchin, Tricklist and Xadia need your key");
        src.source(urchin);
        src.source(aurora);
        src.source(tricklist);
        src.source(xadia);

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
                startAt = dcStart.get() && hypixel.hasKey() ? System.currentTimeMillis() : 0;
            }
        });
        ctx.events().on(LocationEvent.class, e -> {
            startAt = 0;
            told.clear();
            named.clear();
            realNames.clear();
            if (asked.values().stream().mapToInt(Map::size).sum() > KEEP) {   // a long session: start over, not grow forever
                found.clear();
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
    }

    // ------------------------------------------------------------------ looking players up

    /** Once a second on the client thread: ask about new players, then show what's known. */
    private void refresh() {
        if (stopped) return;
        if (!inGame()) {
            clear();
            return;
        }
        long now = System.currentTimeMillis();
        List<UUID> players = players();
        if (usable(urchin)) batch("urchin", players, now, BATCH, part -> urchin.post("/v3/players", body("uuids", part)), Tag::urchin);
        if (usable(aurora)) batch("aurora", players, now, BATCH, part -> aurora.post("/v3/player/blacklist", body("uuids", part)), Tag::aurora);
        if (usable(tricklist) && now - trickAt >= TRICK_GAP) {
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
        if (score.get() && hypixel.hasKey()) {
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
        show(players);
        if (startAt > 0 && (now - startAt > START_WAIT || looked(players))) {
            startAt = 0;
            tellDisconnects(players);
        }
    }

    /** Every player looked up by Hypixel and each blacklist in use. */
    private boolean looked(List<UUID> players) {
        if (players.isEmpty()) return false;
        for (String s : new String[] {"hypixel", "urchin", "aurora", "tricklist", "xadia"}) {
            if (!s.equals("hypixel") && !usable(s.equals("urchin") ? urchin : s.equals("aurora") ? aurora : s.equals("tricklist") ? tricklist : xadia)) continue;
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
        for (String s : new String[] {"urchin", "aurora", "tricklist", "xadia"}) {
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
            ctx.tab().label(id, icons.get() && text != null ? " " + text : null);
            tagLine.set(id, above.get() ? text : null);
            int points = Score.points(tags) + statPoints.getOrDefault(account, 0);
            ctx.tab().rowColor(id, !score.get() ? 0 : points >= DARK ? DARK_ROW : points >= RED ? RED_ROW : 0);
            if (text != null || points >= RED) now.add(id);
            if (!tags.isEmpty() && told.add(account)) alert(account, tags);
        }
        for (UUID id : labelled) {
            if (now.contains(id)) continue;
            ctx.tab().label(id, null);
            ctx.tab().rowColor(id, 0);
            tagLine.set(id, null);
        }
        labelled.clear();
        labelled.addAll(now);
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
        String real = realNames.get(id);
        if (real != null && named.containsValue(id)) return real;
        for (TabEntry e : ctx.game().tabList()) if (id.equals(e.uuid())) return e.name();
        return null;
    }

    private void clear() {
        for (UUID id : labelled) {
            ctx.tab().label(id, null);
            ctx.tab().rowColor(id, 0);
            tagLine.set(id, null);
        }
        labelled.clear();
    }

    /** In a game (not a lobby): from Hypixel's Mod API, or else the scoreboard. */
    private boolean inGame() {
        Location loc = ctx.hypixel().location();
        if (loc != null) return loc.inGame();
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

    private void tagCommand(CommandCall call) throws CommandException {
        if (call.args().size() < 2) throw CommandException.usage();
        if (!urchin.hasKey()) throw new CommandException("Add your Urchin key in Blacklist Tags (or Sources and keys) first");
        if (!urchin.enabled()) throw new CommandException("Urchin is turned off in Blacklist Tags");
        String name = call.arg(0);
        String reason = call.rawArgs().substring(call.rawArgs().indexOf(name) + name.length()).trim();
        UUID id = null;
        for (TabEntry e : ctx.game().tabList()) {
            if (e.name().equalsIgnoreCase(name) && e.uuid() != null && e.uuid().version() == 4) id = e.uuid();
        }
        if (id == null) throw new CommandException(name + " isn't in your game (nicks can't be tagged)");
        UUID who = id;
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
