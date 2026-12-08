package prism.builtin.nicks;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.chat.Button;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.command.CommandException;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ConnectEvent;
import prism.api.event.LocationEvent;
import prism.api.nicks.NickNamedEvent;
import prism.api.game.LocalPlayer;
import prism.api.game.Sidebar;
import prism.api.hypixel.Location;
import prism.api.game.TabEntry;
import prism.api.json.Json;
import prism.api.nametag.NametagLine;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.source.Reply;
import prism.api.source.Source;

/**
 * Nicks: spots nicked players in the tab list (Hypixel gives nicks a different kind of UUID),
 * labels them, and finds who they are: from their skin (free), the numbers in their kill and bed
 * lines (Aurora) and the Denicker database. Every source needs only the player's own key. A nick
 * you blocked is named when your block list shows their real name. Before a Bed Wars game starts
 * names are hidden in tab, but chat shows them: someone who talks there with a name that isn't an
 * account (Mojang) is a nick.
 */
public final class NicksPlugin implements Plugin {
    static final String NICK = "§c[NICK]";
    private static final String[] RANGES = {"100", "200", "500", "1000"};

    private PluginContext ctx;
    private Setting<Boolean> skins, blocks, autoBlock, labels, tags, numbers, denicker, submit, bedlify, trick;
    private Setting<String> range;
    private Source aurora, denickerApi, bedlifyApi, trickApi, mojang;
    private Setting<List<String>> mine;
    private NickLists lists;

    /** The player's own nick sources, each with its URL's path. */
    private List<NickLists.Custom> customs() {
        List<NickLists.Custom> out = new java.util.ArrayList<>();
        for (String url : mine.get()) {
            try {
                out.add(new NickLists.Custom(ctx.sources().custom(url, "Nick lookups"), prism.api.source.Sources.path(url)));
            } catch (RuntimeException e) {
                // a URL Prism turned down: its row says so
            }
        }
        return out;
    }
    private AlertKind spotted, named;
    private NametagLine tagLine;
    private final Skins skinList = new Skins();
    private Blocks blockList;
    /** The nicks in this world, by UUID. */
    private final Map<UUID, Nick> nicks = new ConcurrentHashMap<>();
    /** Nicks who talked before the game started, by lowercase name (no UUID yet: names are hidden in tab). */
    private final Map<String, Nick> pregame = new ConcurrentHashMap<>();
    /** Names already checked in this pregame. */
    private final java.util.Set<String> talked = ConcurrentHashMap.newKeySet();
    private volatile boolean stopped;

    /** One nicked player. */
    static final class Nick {
        final UUID id;
        final String name;
        volatile String real, source;
        /** Waiting on the Denicker database. */
        volatile boolean asking;
        /** Times the lists were asked again after one couldn't say. */
        int tries;
        /** Every list but TrickAPI answered the first time: a retry asks TrickAPI alone. */
        boolean othersSaid;
        volatile boolean told;
        /** When it showed up in tab, and whether auto block has looked at it. */
        final long spottedAt = System.currentTimeMillis();
        boolean blockLooked;
        final Numbers.Hunt hunt = new Numbers.Hunt();

        Nick(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        Section gen = ctx.settings().section("general", "General");
        skins = gen.toggle("skins", "Skin check", true).describe("Finds who a nick is from their skin");
        blocks = gen.toggle("blocks", "Block list", false).describe("Names nicks you blocked, from your /block list");
        autoBlock = gen.toggle("autoBlock", "Auto block nicks", false).describe("Blocks unnamed nicks on other teams until they're named");
        labels = gen.toggle("labels", "Labels in tab", true).describe("[NICK], or their real name once found");
        tags = gen.toggle("tags", "Labels above names", false).describe("The same label over their head");
        aurora = ctx.sources().source("aurora", "Aurora", "Number denicker", "bordic.xyz")
                .key("?key").test("/api/v2/resources/lookup/finals?value=1000&range=0&max=1");
        denickerApi = ctx.sources().source("denicker", "Denicker", "Nick lookups", "http://denicker.ignorelist.com:5025")
                .key("X-API-Key").test("/nick?sources=GAME&nick=Technoblade");   // no https there: a header keeps the key out of logged addresses
        Section ext = ctx.settings().section("sources", "External sources").describe("Each needs your key");
        // each source's key first, then what uses it
        ext.source(aurora);
        numbers = ext.toggle("numbers", "Number denicker", true).describe("Names nicks from the numbers in kill and bed lines").needs(aurora);
        range = ext.choice("range", "Number range", "200", RANGES).describe("How far off a number may be").needs(numbers);
        ext.source(denickerApi);
        denicker = ext.toggle("denicker", "Denicker API", true).describe("Looks nicks up in the Denicker database").needs(denickerApi);
        submit = ext.toggle("submit", "Submit to Denicker", false).describe("Adds nicks Prism names to Denicker, if your key allows").needs(denicker);
        bedlifyApi = ctx.sources().source("bedlify", "Bedlify", "Nick lookups", "api.bedlify.xyz")
                .key("X-API-Key").test("/nick?nick=Technoblade&limit=1");
        ext.source(bedlifyApi);
        bedlify = ext.toggle("bedlify", "Bedlify", true).describe("Looks nicks up in Bedlify's game tracker").needs(bedlifyApi);
        // the same key as Blacklist Tags' Tricklist
        trickApi = ctx.sources().source("tricklist", "TrickAPI", "Nick lookups", "trickapi.duckdns.org")
                .key("API-Key").test("/api/tricklist/view-tags?search=Notch").spacing(NickLists.TRICK_GAP);
        ext.source(trickApi);
        trick = ext.toggle("trick", "TrickAPI", true).describe("Looks nicks up in TrickAPI's queue records").needs(trickApi);
        mine = ext.customSources("custom", "Your sources", "Nick lookups", "{nick}")
                .describe("A URL with {nick} in it, and {key} if it needs one");
        ext.fold();
        lists = new NickLists(denickerApi, denicker::get, bedlifyApi, bedlify::get, trickApi, trick::get, this::customs, ctx.log());
        lists.scheduler(ctx.scheduler());
        mojang = ctx.sources().source("mojang", "Mojang", "Players' names to accounts", "api.mojang.com");

        spotted = ctx.alerts().kind("nick", "Nick", 0xFFFF5555, Route.CARD);
        named = ctx.alerts().kind("named", "Nick named", 0xFFFFAA00, Route.CARD, Route.CHAT, Route.SOUND).tag("Nick");
        tagLine = ctx.nametags().line("nick");

        blockList = new Blocks(ctx, new Blocks.Listener() {
            @Override public void renamed(String old, String now) { fromBlocks(old, now); }

            @Override public void autoBlocked(String nick) {
                ctx.game().say("Auto-blocked " + ctx.game().name(nick), AUTO_BLOCKED,
                        Button.of("§a[Unblock]", "§7Click to unblock §f" + nick, "/unblock " + nick));
            }

            @Override public void unblocked(String name) { ctx.game().say("Unblocked " + ctx.game().name(name)); }

            @Override public void several(List<String> old, List<String> now) {
                named.alert().player(String.join(", ", old)).text("are §f" + String.join("§7, §f", now) + " §8(block list, can't tell which)")
                        .party("Blocked nicks " + String.join(", ", old) + " are " + String.join(", ", now)).send();
            }
        });
        blockList.auto = autoBlock.get();
        autoBlock.onChange(v -> blockList.auto = v);
        ctx.commands().register(Command.builder("unblock")
                .description("Unblocks a player")
                .usage("<name>")
                .executes(call -> {
                    String name = call.arg(0);
                    if (!name.matches("[A-Za-z0-9_]{1,16}")) throw new CommandException("Usage: /unblock <name>");
                    blockList.unblock(name);
                })
                .build());
        labels.onChange(v -> relabel());
        tags.onChange(v -> relabel());
        ctx.events().on(LocationEvent.class, e -> {
            askParty();
            blockList.dropPendingAdds();
            forget();
            dropOld();
            // a replay answers every command with "Command not supported!": the list waits for a real server
            if (blocks.get() && !replaying(e.location())) blockList.moved();
        });
        ctx.events().on(ConnectEvent.class, e -> ctx.scheduler().runOnClientThread(blockList::connected));
        ctx.events().on(ChatReceiveEvent.class, this::chat);
        ctx.scheduler().every(1000, this::refresh);
    }

    @Override
    public void onDisable() {
        stopped = true;   // Prism takes the labels and the name tag line away itself
        nicks.clear();
    }

    /** A new server: everyone there is new. */
    private void forget() {
        for (Nick n : nicks.values()) {
            ctx.tab().label(n.id, null);
            tagLine.set(n.id, null);
        }
        nicks.clear();
        pregame.clear();
        talked.clear();
    }

    /** Once a second on the client thread: new nicks in tab, and everyone's labels. */
    private void refresh() {
        if (stopped) return;
        LocalPlayer me = ctx.game().player();
        UUID mine = me == null ? null : me.uuid();
        List<TabEntry> tab = ctx.game().tabList();
        for (TabEntry e : tab) {
            UUID id = e.uuid();
            if (id == null || id.version() != 1 || id.equals(mine)) continue;   // nicks have version 1 UUIDs
            if (!nicks.containsKey(id)) {
                Nick n = new Nick(id, e.name());
                nicks.put(id, n);
                Nick before = pregame.remove(n.name.toLowerCase(Locale.ROOT));
                if (before != null) {   // talked in pregame: already said, now with a UUID (and a skin)
                    n.real = before.real;
                    n.source = before.source;
                    n.told = before.told;
                    if (n.real != null) {
                        announce(n);
                        continue;
                    }
                }
                blockList.seen(n.name);
                spot(n, e.textures());
            }
        }
        // nicks who left tab stay known until you change server: Hypixel takes players out of tab
        // while they're dead and puts them back on respawn, which isn't a new nick
        relabel();
        if (blockList.auto) autoBlock(tab, me);
    }

    private static boolean replaying(Location loc) {
        return loc != null && (loc.is("REPLAY") || (loc.server() != null && loc.server().toLowerCase(Locale.ROOT).startsWith("replay")));
    }

    /** Sources get this long to name a nick before auto block blocks it. */
    private static final long BLOCK_AFTER = Long.getLong("prism.nicks.blockAfter", 5000L);

    /** The hover on an auto block line. */
    private static final String AUTO_BLOCKED = "§7Blocked until this nick is named.";

    /** In a Bed Wars game: nicks on other teams that nothing named in BLOCK_AFTER are blocked. */
    private void autoBlock(List<TabEntry> tab, LocalPlayer me) {
        Location loc = ctx.hypixel().location();
        if (me == null || loc == null || !loc.inGame() || !loc.is("BEDWARS")) return;
        String myTeam = null;
        for (TabEntry e : tab) if (me.uuid() != null && me.uuid().equals(e.uuid()) && e.team() != null) myTeam = e.team().name();
        if (myTeam == null) return;   // teams not known yet (pregame): nobody can be told apart from a teammate
        if (partyIds.size() > teamSize(loc.mode())) return;   // your party spans teams: a nick may be one of them
        long now = System.currentTimeMillis();
        for (TabEntry e : tab) {
            Nick n = e.uuid() == null ? null : nicks.get(e.uuid());
            if (n == null || n.blockLooked || n.real != null || n.asking || now - n.spottedAt < BLOCK_AFTER) continue;
            if (e.team() == null || myTeam.equals(e.team().name())) continue;   // never your teammates
            n.blockLooked = true;
            if (blockList.autoBlock(n.name)) ctx.log().info("Auto block: " + n.name);
        }
    }

    /** Players on a team in this Bed Wars mode. */
    static int teamSize(String mode) {
        String m = mode == null ? "" : mode.toUpperCase(Locale.ROOT);
        if (m.contains("EIGHT_ONE")) return 1;
        if (m.contains("EIGHT_TWO")) return 2;
        if (m.contains("FOUR_THREE")) return 3;
        if (m.contains("CASTLE")) return 40;
        return 4;
    }

    private void relabel() {
        for (Nick n : nicks.values()) {
            String text = n.real == null ? NICK : "§c(" + n.real + ")";
            ctx.tab().label(n.id, labels.get() ? " " + text : null);
            tagLine.set(n.id, tags.get() ? text : null);
        }
    }

    /** Cached answers, so the same nick or number isn't asked twice: names for an hour, misses for 10 minutes. */
    private static final long KEEP_NAMED = 60 * 60_000L, KEEP_MISS = 10 * 60_000L;
    /** Lowercase nick -> {real name, source, when}; nicks Denicker didn't know -> when. */
    private final Map<String, Object[]> known = new ConcurrentHashMap<>();
    private final Map<String, Long> unknown = new ConcurrentHashMap<>();
    /** Aurora number lookups: "kind number range" -> {answer, when}. */
    private final Map<String, Object[]> numberAnswers = new ConcurrentHashMap<>();

    /** Drops cached answers whose time is up (a long session would otherwise keep them all). */
    private void dropOld() {
        long now = System.currentTimeMillis();
        known.values().removeIf(k -> now - (Long) k[2] >= KEEP_NAMED);
        unknown.values().removeIf(at -> now - at >= KEEP_MISS);
        numberAnswers.values().removeIf(a -> now - (Long) a[1] >= KEEP_MISS);
        if (accounts.size() > 2000) accounts.clear();
        if (submitted.size() > 2000) submitted.clear();
    }

    /** A nick just showed up: what's already known, their skin, then the Denicker database. */
    private void spot(Nick n, String textures) {
        long now = System.currentTimeMillis();
        Object[] k = known.get(n.name.toLowerCase(Locale.ROOT));
        if (k != null && now - (Long) k[2] < KEEP_NAMED) {
            name(n, (String) k[0], (String) k[1], false);
            return;
        }
        String real = skins.get() ? skinList.realName(n.name, textures) : null;
        if (real != null) {
            name(n, real, "skin", false);
            return;
        }
        Long miss = unknown.get(n.name.toLowerCase(Locale.ROOT));
        boolean askedLately = miss != null && now - miss < KEEP_MISS;
        List<NickLists.Ask> asks = askedLately ? java.util.Collections.emptyList() : lists.asks(n.name);
        if (!asks.isEmpty()) {
            n.asking = true;
            NickLists.all(asks, ctx.scheduler()).thenAccept(found -> ctx.scheduler().runOnClientThread(() -> fromLists(n, found, false)));
            return;
        }
        unnamed(n);
    }

    /** TrickAPI's turn was free again: only TrickAPI is asked, the other lists already answered. */
    private void askTrickAgain(Nick n) {
        List<NickLists.Ask> asks = lists.asks(n.name, true);
        if (asks.isEmpty()) return;
        n.asking = true;
        NickLists.all(asks, ctx.scheduler()).thenAccept(found -> ctx.scheduler().runOnClientThread(() -> fromLists(n, found, true)));
    }

    /** Every nick list's answer is in (or out of time): the newest record names the nick. */
    private void fromLists(Nick n, List<NickLists.Found> found, boolean trickOnly) {
        n.asking = false;
        if (stopped || current(n) != n || n.real != null) return;
        NickLists.Found best = NickLists.newest(found);
        if (best != null) {
            name(n, best.real, best.source, false);
            return;
        }
        boolean allSaid = !trickOnly || n.othersSaid, soon = false, others = true;
        for (NickLists.Found f : found) {
            if (!f.answered) allSaid = false;
            if (f.soon) soon = true;
            if (!f.answered && !"TrickAPI".equals(f.source)) others = false;
        }
        if (!trickOnly) n.othersSaid = others;
        if (allSaid) unknown.put(n.name.toLowerCase(Locale.ROOT), System.currentTimeMillis());
        else if (soon && n.tries++ < 2) {   // TrickAPI's turn was taken: ask again once it's free
            ctx.scheduler().later(NickLists.AGAIN, () -> ctx.scheduler().runOnClientThread(() -> {
                if (stopped || current(n) != n || n.real != null || n.asking) return;
                if (n.othersSaid) askTrickAgain(n);
                else spot(n, null);
            }));
        }
        unnamed(n);
    }

    /** Nobody could name them (yet): one alert. */
    private void unnamed(Nick n) {
        if (n.told || n.real != null) return;
        n.told = true;
        spotted.alert().player(n.name).text("is nicked").party(n.name + " is nicked").send();
    }

    private void name(Nick n, String real, String source, boolean guess) {
        if (guess) {
            spotted.alert().player(n.name).text("is likely §f" + real + " §8(numbers)").party(null).send();
            return;
        }
        n.real = real;
        n.source = source;
        known.put(n.name.toLowerCase(Locale.ROOT), new Object[] {real, source, System.currentTimeMillis()});
        blockList.named(n.name, real);
        blockList.unblockNamed(n.name, real);
        n.told = true;
        relabel();
        tellNamed(n.name, real, source);
        announce(n);
        if (source.equals("skin") || source.equals("numbers")) submit(n.name, real, source);
    }

    /** Your party's accounts (you too), from Hypixel's Mod API at each world change. */
    private volatile java.util.Set<UUID> partyIds = java.util.Collections.emptySet();

    private void askParty() {
        ctx.hypixel().party().whenComplete((p, err) -> {
            if (p != null) partyIds = new java.util.HashSet<>(p.members().keySet());
        });
    }

    /** The "Nick named" alert, except for someone in your party (a nicked teammate). */
    private void tellNamed(String nick, String real, String source) {
        String lower = real.toLowerCase(Locale.ROOT);
        Runnable send = () -> named.alert().player(nick).text("is §f" + real + Style.source(source)).party(nick + " is " + real).send();
        UUID id = accounts.get(lower);
        if (id != null || partyIds.size() < 2 || !mojang.enabled()) {
            if (id == null || !partyIds.contains(id)) send.run();
            return;
        }
        // in a party: who the name is first, so a teammate isn't told
        mojang.get("/users/profiles/minecraft/" + enc(real)).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
            UUID u = account(r);
            if (u != null) accounts.put(lower, u);
            if (!stopped && (u == null || !partyIds.contains(u))) send.run();
        }));
    }

    /** The account in Mojang's answer, or null. */
    private static UUID account(Reply r) {
        if (!r.ok()) return null;
        try {
            String hex = Json.str(Json.parse(r.body()), "id");
            if (hex == null || hex.length() != 32) return null;
            return new UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16), Long.parseUnsignedLong(hex.substring(16), 16));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Real names -> accounts (Mojang), so each is asked once. */
    private final Map<String, UUID> accounts = new ConcurrentHashMap<>();

    /** Tells other plugins (Stats, Blacklist Tags) who a nick in tab is, once the account is known. */
    private void announce(Nick n) {
        if (nicks.get(n.id) != n || n.real == null || !mojang.enabled()) return;   // pregame nicks have no tab row yet
        String real = n.real, lower = real.toLowerCase(Locale.ROOT);
        UUID known = accounts.get(lower);
        if (known != null) {
            ctx.events().post(new NickNamedEvent(n.id, n.name, known, real));
            return;
        }
        mojang.get("/users/profiles/minecraft/" + enc(real)).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
            UUID id = account(r);
            if (stopped || id == null) return;
            accounts.put(lower, id);
            if (nicks.get(n.id) == n) ctx.events().post(new NickNamedEvent(n.id, n.name, id, real));
        }));
    }

    /** Names already sent to Denicker (nick|real), and whether the key turned out not to allow adding. */
    private final java.util.Set<String> submitted = ConcurrentHashMap.newKeySet();
    private volatile boolean cantSubmit;

    /** Sends a nick found from a skin or numbers to Denicker: the real name's account from Mojang first. */
    private void submit(String nick, String real, String how) {
        if (!submit.get() || cantSubmit || !denickerApi.enabled() || !denickerApi.hasKey()) return;
        if (!submitted.add(nick.toLowerCase(Locale.ROOT) + "|" + real.toLowerCase(Locale.ROOT))) return;
        mojang.get("/users/profiles/minecraft/" + enc(real)).thenAccept(r -> {
            String uuid = null, name = real;
            if (r.ok()) {
                try {
                    Object body = Json.parse(r.body());
                    uuid = Json.str(body, "id");
                    if (Json.str(body, "name") != null) name = Json.str(body, "name");
                } catch (RuntimeException e) {
                    uuid = null;
                }
            }
            if (uuid == null) return;   // not an account (or Mojang is down): nothing to send
            // GET /add takes the key like every other call here (POST /add wants it in a header)
            denickerApi.get("/add?nick=" + enc(nick) + "&username=" + enc(name) + "&uuid=" + uuid
                    + "&source=" + enc("Prism (" + how + ")")).thenAccept(a -> {
                if (a.ok()) ctx.log().info("Denicker: added " + nick + " as " + real);
                else if (a.status() == 403) {
                    cantSubmit = true;
                    ctx.log().info("Denicker: your key can't add nicks, so none are sent");
                } else if (a.status() != 429) {   // 429: someone sent it already
                    ctx.log().info("Denicker: couldn't add " + nick + " (" + (a.error().isEmpty() ? "HTTP " + a.status() : a.error()) + ")");
                }
            });
        });
    }

    /** A blocked name changed: the nick is that player (or someone you blocked changed name). */
    private void fromBlocks(String old, String real) {
        Nick n = byName(old);
        if (n != null) name(n, real, "block list", false);
        else tellNamed(old, real, "block list");
    }

    // ------------------------------------------------------------------ numbers

    private void chat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        if ((blocks.get() || autoBlock.get()) && blockList.line(e.message())) {
            e.cancel();
            return;
        }
        if (!system(e)) talk(e.message());
        if (!numbers.get()) return;
        Numbers.Seen seen = Numbers.read(e.message());
        if (seen == null) return;
        Nick n = byName(seen.nick);
        if (n == null || n.real != null || n.hunt.done || n.hunt.asking) return;
        if ("finals".equals(seen.kind) ? n.hunt.finals : n.hunt.beds) return;
        if (!aurora.enabled() || !aurora.hasKey()) return;
        String key = seen.kind + " " + seen.number + " " + range.get();
        Object[] cached = numberAnswers.get(key);
        if (cached != null && System.currentTimeMillis() - (Long) cached[1] < KEEP_MISS) {
            fromNumbers(n, seen, cached[0]);
            return;
        }
        n.hunt.asking = true;
        aurora.get("/api/v2/resources/lookup/" + seen.kind + "?value=" + seen.number + "&range=" + range.get() + "&max=" + Numbers.MAX)
                .thenAccept(r -> ctx.scheduler().runOnClientThread(() -> fromAurora(n, seen, key, r)));
    }

    private void fromAurora(Nick n, Numbers.Seen seen, String key, Reply r) {
        n.hunt.asking = false;
        if (stopped) return;
        if (!r.ok()) {
            ctx.log().info("Aurora: " + (r.error().isEmpty() ? "HTTP " + r.status() : r.error()));
            return;
        }
        Object body;
        try {
            body = Json.parse(r.body());
        } catch (RuntimeException ex) {
            ctx.log().warn("Aurora sent an answer that couldn't be read");
            return;
        }
        if (!Boolean.TRUE.equals(Json.at(body, "success"))) {
            ctx.log().info("Aurora refused: " + Json.str(body, "cause"));
            return;
        }
        numberAnswers.put(key, new Object[] {body, System.currentTimeMillis()});
        fromNumbers(n, seen, body);
    }

    private void fromNumbers(Nick n, Numbers.Seen seen, Object body) {
        if (nicks.get(n.id) != n || n.real != null) return;
        String real = n.hunt.take(seen, body);
        if (real == null || real.isEmpty()) return;
        name(n, real, "numbers", n.hunt.several());
    }

    // ------------------------------------------------------------------ pregame

    /** "[123✫] [MVP+] Name: hi" (ranks and levels in brackets, then the name). */
    private static final Pattern TALK = Pattern.compile("^(?:\\[[^\\]]{1,24}\\] )*([A-Za-z0-9_]{1,16}): .+");

    /** Hypixel's own red lines ("Usage: ...", "Error: ...") look like someone talking; a red name without a rank never is. */
    private static boolean system(ChatReceiveEvent e) {
        String f = e.formatted() == null ? "" : e.formatted();
        while (f.startsWith("§r")) f = f.substring(2);
        return f.startsWith("§c") && !e.message().startsWith("[");
    }

    /** Someone talked: before the game starts, a name that isn't an account is a nick. */
    private void talk(String line) {
        Matcher m = TALK.matcher(line);
        if (!m.matches()) return;
        String name = m.group(1);
        String lower = name.toLowerCase(Locale.ROOT);
        LocalPlayer me = ctx.game().player();
        if (me != null && (me.shownName().equalsIgnoreCase(name) || me.name().equalsIgnoreCase(name))) return;
        if (!mojang.enabled() || !inPregame() || !talked.add(lower)) return;
        mojang.get("/users/profiles/minecraft/" + enc(name)).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
            if (stopped || !talked.contains(lower) || pregame.containsKey(lower)) return;
            if (r.status() != 404 && r.status() != 204) {   // an account, or Mojang didn't answer
                if (!r.ok()) ctx.log().info("Mojang: " + (r.error().isEmpty() ? "HTTP " + r.status() : r.error()));
                return;
            }
            Nick n = new Nick(UUID.nameUUIDFromBytes(("nick:" + lower).getBytes(StandardCharsets.UTF_8)), name);
            pregame.put(lower, n);
            blockList.seen(n.name);
            spot(n, null);
        }));
    }

    /** A Bed Wars game that hasn't started: the sidebar says it's waiting or counting down. */
    private boolean inPregame() {
        Location loc = ctx.hypixel().location();
        if (loc != null && !(loc.is("BEDWARS") && loc.inGame())) return false;
        Sidebar side = ctx.game().sidebar();
        if (side == null) return false;
        if (loc == null && !plain(side.title()).toUpperCase(Locale.ROOT).contains("BED WARS")) return false;
        for (String l : side.lines()) {
            String p = plain(l);
            if (p.contains("Waiting") || p.contains("Starting in")) return true;
        }
        return false;
    }

    private static String plain(String s) { return s.replaceAll("§.", ""); }

    /** The nick this one is filed as now (pregame nicks by name, the rest by UUID). */
    private Nick current(Nick n) {
        Nick k = nicks.get(n.id);
        return k != null ? k : pregame.get(n.name.toLowerCase(Locale.ROOT));
    }

    private Nick byName(String name) {
        for (Nick n : nicks.values()) if (n.name.equalsIgnoreCase(name)) return n;
        return pregame.get(name.toLowerCase(Locale.ROOT));
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }
}
