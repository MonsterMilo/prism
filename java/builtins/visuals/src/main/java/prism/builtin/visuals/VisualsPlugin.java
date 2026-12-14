package prism.builtin.visuals;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.Subscription;
import prism.api.chat.ChatBox;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ChatScreenClickEvent;
import prism.api.event.ChatScreenDrawEvent;
import prism.api.event.ChatScreenKeyEvent;
import prism.api.event.LocationEvent;
import prism.api.event.PacketReceiveEvent;
import prism.api.event.TickEvent;
import prism.api.game.TabEntry;
import prism.api.hypixel.Location;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * Visuals: chat tabs, search, heads and a chat cleaner; the hotbar's selection sliding; hitboxes in
 * team colours; lobby sounds muted.
 */
public final class VisualsPlugin implements Plugin {
    /** Minecraft's colour codes 0-f as RGB. */
    private static final int[] COLORS = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    private PluginContext ctx;
    private ChatBox chat;
    private final Tabs tabs = new Tabs();
    private final Cleaner cleaner = new Cleaner();
    private Setting<Boolean> tabsOn, searchOn, headsOn, hotbarOn, hitboxesOn;
    private Subscription filter, heads, slide, boxes;
    /** Players' team colours from the tab list (read once a second). */
    private final Map<UUID, Integer> teamColors = new ConcurrentHashMap<>();
    private long colorsAt;
    private Setting<Boolean> lobbyMute, tabAds, tabStats, tabHeads, tabPing;
    private Setting<String> tabHide;
    private Setting<Integer> tabOpacity;
    /** In a main lobby (not a pregame or a game): read on the network thread. */
    private volatile boolean inLobby;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        chat = ctx.game().chatBox();
        Section c = ctx.settings().section("chat", "Chat");
        tabsOn = c.toggle("tabs", "Chat tabs", true).describe("Tabs on the line you type in: All, Party and Guild");
        searchOn = c.toggle("search", "Chat search", true).describe("A Search tab that finds recent messages as you type");
        // heads need the chat drawn the game's way (not on Lunar): no switch where they can't show
        if (chat != null && chat.headsAvailable()) headsOn = c.toggle("heads", "Chat heads", false).describe("Player heads before their messages");
        cleaner.settings(ctx.settings().section("cleaner", "Chat cleaner"));
        Section g = ctx.settings().section("game", "In game");
        hotbarOn = g.toggle("hotbar", "Hotbar slide", false).describe("The selection box slides between slots");
        hitboxesOn = g.toggle("hitboxes", "Team hitboxes", true).describe("F3+B hitboxes in each player's team colour");
        lobbyMute = g.toggle("lobbymute", "Mute lobby sounds", false).describe("Silences server sounds in main lobbies");
        Section t = ctx.settings().section("tab", "Tab list");
        tabAds = t.toggle("ads", "Hide ads", true).describe("Hides the Hypixel IP and store lines");
        tabStats = t.toggle("stats", "Hide game stats", false).describe("Hides the Kills, Final Kills and Beds Broken line");
        tabHide = t.text("hide", "Hide lines with", "").describe("Hides header and footer lines with any of these words, split by commas");
        tabHeads = t.toggle("heads", "Player heads", true).describe("Heads next to names");
        tabPing = t.toggle("ping", "Ping", true).describe("Ping bars next to names");
        tabOpacity = t.slider("opacity", "Background opacity", 100, 0, 100).describe("0 is see-through, 100 is the game's");
        for (Setting<?> st : new Setting<?>[] {tabAds, tabStats, tabHide}) st.onChange(v -> applyTabLines());
        tabHeads.onChange(v -> ctx.tab().heads(v));
        tabPing.onChange(v -> ctx.tab().ping(v));
        tabOpacity.onChange(v -> ctx.tab().opacity(v));
        applyTabLines();
        ctx.tab().heads(tabHeads.get());
        ctx.tab().ping(tabPing.get());
        ctx.tab().opacity(tabOpacity.get());
        ctx.events().on(LocationEvent.class, e -> inLobby = mainLobby(e.location()));
        inLobby = mainLobby(ctx.hypixel().location());
        // sounds the server plays (NPCs, music, pings); your own steps and clicks are the game's
        ctx.events().on(PacketReceiveEvent.class, e -> {
            if (inLobby && lobbyMute.get() && "S29PacketSoundEffect".equals(e.name())) e.cancel();
        });

        ctx.events().on(ChatReceiveEvent.class, e -> {
            cleaner.chat(e);
            if (!e.isCancelled() && e.type() != ChatReceiveEvent.Type.ACTION_BAR) tabs.arrived(e.message().trim());
        });
        if (chat != null) {
            tabs.chat(chat);
            ctx.events().on(ChatScreenDrawEvent.class, e -> {
                height = e.height();
                if (tabs.tabs || tabs.search) tabs.draw(e, ctx.game().draw());
            });
            ctx.events().on(ChatScreenClickEvent.class, e -> {
                if (tabs.tabs || tabs.search) tabs.click(e, ctx.game().draw(), height);
            });
            ctx.events().on(ChatScreenKeyEvent.class, tabs::key);
            tabsOn.onChange(v -> applyTabs());
            searchOn.onChange(v -> applyTabs());
            if (headsOn != null) headsOn.onChange(v -> applyHeads());
            applyTabs();
            applyHeads();
        }
        if (ctx.game().visuals() != null) {
            hotbarOn.onChange(v -> applyHotbar());
            hitboxesOn.onChange(v -> applyHitboxes());
            applyHotbar();
            applyHitboxes();
        }
        ctx.events().on(TickEvent.class, e -> tick());
    }

    @Override
    public void onDisable() {
        for (Subscription s : new Subscription[] {filter, heads, slide, boxes}) if (s != null) s.cancel();
        filter = heads = slide = boxes = null;
        teamColors.clear();
    }

    /** A main lobby (Hypixel names it: "lobby3"), not a pregame or a game. */
    static boolean mainLobby(Location loc) {
        return loc != null && loc.lobby() != null && !loc.lobby().isEmpty();
    }

    /** The screen's height when the chat screen was last drawn (for its clicks). */
    private int height = 240;

    private void applyTabs() {
        tabs.tabs = tabsOn.get();
        tabs.search = searchOn.get();
        boolean want = tabs.tabs || tabs.search;
        if (want && filter == null) filter = chat.filter(tabs::visible);
        if (!want && filter != null) {
            filter.cancel();
            filter = null;
        }
        tabs.reset();
    }

    private void applyHeads() {
        if (headsOn == null) return;
        if (headsOn.get() && heads == null) {
            heads = chat.heads(Kind::sender);
            chat.refresh();
        } else if (!headsOn.get() && heads != null) {
            heads.cancel();
            heads = null;
        }
    }

    private void applyHotbar() {
        if (hotbarOn.get() && slide == null) slide = ctx.game().visuals().hotbarSlide();
        else if (!hotbarOn.get() && slide != null) {
            slide.cancel();
            slide = null;
        }
    }

    private void applyTabLines() {
        boolean ads = tabAds.get(), stats = tabStats.get();
        java.util.List<String> words = words(tabHide.get());
        if (!ads && !stats && words.isEmpty()) {
            ctx.tab().hideFooterLines(null);
            ctx.tab().hideHeaderLines(null);
            return;
        }
        ctx.tab().hideFooterLines(line -> hiddenLine(line, ads, stats, words, "store.hypixel.net"));
        ctx.tab().hideHeaderLines(line -> hiddenLine(line, ads, stats, words, "mc.hypixel.net"));
    }

    /** The words in a "Hide lines with" value: split by commas, trimmed, lower case, blanks left out. */
    static java.util.List<String> words(String value) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (value == null) return out;
        for (String w : value.split(",")) {
            w = w.trim().toLowerCase(java.util.Locale.ROOT);
            if (!w.isEmpty()) out.add(w);
        }
        return out;
    }

    /** Whether a header or footer line (plain text) is hidden; {@code ad} is the ad's address in that part. */
    static boolean hiddenLine(String plain, boolean ads, boolean stats, java.util.List<String> words, String ad) {
        String l = plain.toLowerCase(java.util.Locale.ROOT);
        if (ads && l.contains(ad)) return true;
        if (stats && (l.startsWith("kills:") || l.contains("final kills:") || l.contains("beds broken:"))) return true;
        for (String w : words) if (l.contains(w)) return true;
        return false;
    }

    private void applyHitboxes() {
        if (hitboxesOn.get() && boxes == null) boxes = ctx.game().visuals().hitboxColors(teamColors::get);
        else if (!hitboxesOn.get() && boxes != null) {
            boxes.cancel();
            boxes = null;
        }
    }

    private void tick() {
        if (chat != null) tabs.tick();
        long now = System.currentTimeMillis();
        if (boxes == null || now - colorsAt < 1000) return;
        colorsAt = now;
        Map<UUID, Integer> fresh = new java.util.HashMap<>();
        for (TabEntry t : ctx.game().tabList()) {
            if (t.uuid() == null || t.team() == null) continue;
            int code = Character.digit(t.team().color(), 16);
            if (code >= 0) fresh.put(t.uuid(), COLORS[code]);
        }
        teamColors.keySet().retainAll(fresh.keySet());
        teamColors.putAll(fresh);
    }
}
