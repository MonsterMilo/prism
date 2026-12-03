package prism.builtin.nicks;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ConnectEvent;
import prism.api.event.LocationEvent;
import prism.api.game.LocalPlayer;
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
 * you blocked is named when your block list shows their real name.
 */
public final class NicksPlugin implements Plugin {
    static final String NICK = "§c[NICK]";
    private static final String[] RANGES = {"100", "200", "500", "1000"};

    private PluginContext ctx;
    private Setting<Boolean> skins, blocks, labels, tags, numbers, denicker;
    private Setting<String> range;
    private Source aurora, denickerApi;
    private AlertKind spotted, named;
    private NametagLine tagLine;
    private final Skins skinList = new Skins();
    private Blocks blockList;
    /** The nicks in this world, by UUID. */
    private final Map<UUID, Nick> nicks = new ConcurrentHashMap<>();
    private volatile boolean stopped;

    /** One nicked player. */
    static final class Nick {
        final UUID id;
        final String name;
        volatile String real, source;
        /** Waiting on the Denicker database. */
        volatile boolean asking;
        volatile boolean told;
        final Numbers.Hunt hunt = new Numbers.Hunt();

        Nick(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        Section gen = ctx.settings().section("general", "Nicks");
        skins = gen.toggle("skins", "Skin check", true).describe("Names nicks who kept their own skin");
        blocks = gen.toggle("blocks", "Block list", true).describe("Says who a nick you blocked was once they change name");
        labels = gen.toggle("labels", "Labels in tab", true).describe("[NICK], or their real name once found");
        tags = gen.toggle("tags", "Labels above names", true).describe("The same label over their head");
        aurora = ctx.sources().source("aurora", "Aurora", "Number denicker", "bordic.xyz")
                .key("?key").test("/api/v2/resources/lookup/finals?value=1000&range=0&max=1");
        denickerApi = ctx.sources().source("denicker", "Denicker", "Nick lookups", "http://denicker.ignorelist.com:5025")
                .key("?key").test("/nick?sources=GAME&nick=Technoblade");
        Section ext = ctx.settings().section("sources", "External sources").describe("Each needs your key");
        numbers = ext.toggle("numbers", "Number denicker", true).describe("Names nicks from the numbers in kill and bed lines (Aurora)");
        range = ext.choice("range", "Number range", "200", RANGES).describe("How far off a number may be");
        ext.source(aurora);
        denicker = ext.toggle("denicker", "Denicker API", true).describe("Looks nicks up in the Denicker database");
        ext.source(denickerApi);

        spotted = ctx.alerts().kind("nick", "Nick", 0xFFFF5555, Route.CARD);
        named = ctx.alerts().kind("named", "Nick named", 0xFFFFAA00, Route.CARD, Route.CHAT, Route.SOUND);
        tagLine = ctx.nametags().line("nick");

        blockList = new Blocks(ctx, new Blocks.Listener() {
            @Override public void renamed(String old, String now) { fromBlocks(old, now); }

            @Override public void several(List<String> old, List<String> now) {
                named.alert().player(String.join(", ", old)).text("are §6" + String.join("§7, §6", now) + " §8(block list, can't tell which)")
                        .party("Blocked nicks " + String.join(", ", old) + " are " + String.join(", ", now)).send();
            }
        });
        labels.onChange(v -> relabel());
        tags.onChange(v -> relabel());
        ctx.events().on(LocationEvent.class, e -> {
            forget();
            if (blocks.get()) blockList.moved();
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
    }

    /** Once a second on the client thread: new nicks in tab, and everyone's labels. */
    private void refresh() {
        if (stopped) return;
        LocalPlayer me = ctx.game().player();
        UUID mine = me == null ? null : me.uuid();
        List<TabEntry> tab = ctx.game().tabList();
        java.util.Set<UUID> here = new java.util.HashSet<>();
        for (TabEntry e : tab) {
            UUID id = e.uuid();
            if (id == null || id.version() != 1 || id.equals(mine)) continue;   // nicks have version 1 UUIDs
            here.add(id);
            if (!nicks.containsKey(id)) {
                Nick n = new Nick(id, e.name());
                nicks.put(id, n);
                blockList.seen(n.name);
                spot(n, e.textures());
            }
        }
        nicks.keySet().removeIf(id -> {
            if (here.contains(id)) return false;
            ctx.tab().label(id, null);
            tagLine.set(id, null);
            return true;
        });
        relabel();
    }

    private void relabel() {
        for (Nick n : nicks.values()) {
            String text = n.real == null ? NICK : "§c(" + n.real + ")";
            ctx.tab().label(n.id, labels.get() ? " " + text : null);
            tagLine.set(n.id, tags.get() ? text : null);
        }
    }

    /** A nick just showed up: their skin first, then the Denicker database. */
    private void spot(Nick n, String textures) {
        String real = skins.get() ? skinList.realName(n.name, textures) : null;
        if (real != null) {
            name(n, real, "skin", false);
            return;
        }
        if (denicker.get() && denickerApi.enabled() && denickerApi.hasKey()) {
            n.asking = true;
            denickerApi.get("/nick?sources=GAME&nick=" + enc(n.name)).thenAccept(r ->
                    ctx.scheduler().runOnClientThread(() -> fromDenicker(n, r)));
            return;
        }
        unnamed(n);
    }

    private void fromDenicker(Nick n, Reply r) {
        n.asking = false;
        if (stopped || nicks.get(n.id) != n || n.real != null) return;
        String real = null;
        if (r.ok()) {
            try {
                Object body = Json.parse(r.body());
                Object list = Json.at(body, "nicks");
                if (list instanceof List && !((List<?>) list).isEmpty()) real = Json.str(((List<?>) list).get(0), "username");
            } catch (RuntimeException e) {
                ctx.log().warn("Denicker sent an answer that couldn't be read");
            }
        } else if (r.status() != 404) {
            ctx.log().info("Denicker: " + (r.error().isEmpty() ? "HTTP " + r.status() : r.error()));
        }
        if (real != null) name(n, real, "Denicker", false);
        else unnamed(n);
    }

    /** Nobody could name them (yet): one alert. */
    private void unnamed(Nick n) {
        if (n.told || n.real != null) return;
        n.told = true;
        spotted.alert().player(n.name).text("is nicked").party(n.name + " is nicked").send();
    }

    private void name(Nick n, String real, String source, boolean guess) {
        if (guess) {
            spotted.alert().player(n.name).text("is likely §6" + real + " §8(numbers)").party(null).send();
            return;
        }
        n.real = real;
        n.source = source;
        blockList.named(n.name, real);
        n.told = true;
        relabel();
        named.alert().player(n.name).text("is §6" + real + " §8(" + source + ")").party(n.name + " is " + real).send();
    }

    /** A blocked name changed: the nick is that player (or someone you blocked changed name). */
    private void fromBlocks(String old, String real) {
        Nick n = byName(old);
        if (n != null) name(n, real, "block list", false);
        else named.alert().player(old).text("is §6" + real + " §8(block list)").party(old + " is " + real).send();
    }

    // ------------------------------------------------------------------ numbers

    private void chat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        if (blocks.get() && blockList.line(e.message())) {
            e.cancel();
            return;
        }
        if (!numbers.get()) return;
        Numbers.Seen seen = Numbers.read(e.message());
        if (seen == null) return;
        Nick n = byName(seen.nick);
        if (n == null || n.real != null || n.hunt.done || n.hunt.asking) return;
        if ("finals".equals(seen.kind) ? n.hunt.finals : n.hunt.beds) return;
        if (!aurora.enabled() || !aurora.hasKey()) return;
        n.hunt.asking = true;
        aurora.get("/api/v2/resources/lookup/" + seen.kind + "?value=" + seen.number + "&range=" + range.get() + "&max=" + Numbers.MAX)
                .thenAccept(r -> ctx.scheduler().runOnClientThread(() -> fromAurora(n, seen, r)));
    }

    private void fromAurora(Nick n, Numbers.Seen seen, Reply r) {
        n.hunt.asking = false;
        if (stopped || nicks.get(n.id) != n || n.real != null) return;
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
        String real = n.hunt.take(seen, body);
        if (real == null || real.isEmpty()) return;
        name(n, real, "numbers", n.hunt.several());
    }

    private Nick byName(String name) {
        for (Nick n : nicks.values()) if (n.name.equalsIgnoreCase(name)) return n;
        return null;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }
}
