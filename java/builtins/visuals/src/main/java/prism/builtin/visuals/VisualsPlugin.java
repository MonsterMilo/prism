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
 * Visuals: chat tabs, search, faces and a chat cleaner; the hotbar's selection sliding; hitboxes in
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
    private Setting<Boolean> lobbyMute;
    /** In a main lobby (not a pregame or a game): read on the network thread. */
    private volatile boolean inLobby;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        chat = ctx.game().chatBox();
        Section c = ctx.settings().section("chat", "Chat");
        tabsOn = c.toggle("tabs", "Chat tabs", true).describe("Tabs on the line you type in: All, Party and Guild");
        searchOn = c.toggle("search", "Chat search", true).describe("A Search tab that finds recent messages as you type");
        // faces need the chat drawn the game's way (not on Lunar): no switch where they can't show
        if (chat != null && chat.headsAvailable()) headsOn = c.toggle("heads", "Chat heads", false).describe("Player faces before their messages");
        cleaner.settings(ctx.settings().section("cleaner", "Chat cleaner"));
        Section g = ctx.settings().section("game", "In game");
        hotbarOn = g.toggle("hotbar", "Hotbar slide", false).describe("The selection box slides between slots");
        hitboxesOn = g.toggle("hitboxes", "Team hitboxes", true).describe("Hitboxes (F3+B) in each player's team colour, arrows in their shooter's");
        Setting<Boolean> storeAd = g.toggle("storead", "Hide tab ads", true).describe("Takes the MC.HYPIXEL.NET and STORE.HYPIXEL.NET lines out of the tab list");
        storeAd.onChange(v -> applyStoreAd(v));
        applyStoreAd(storeAd.get());
        lobbyMute = g.toggle("lobbymute", "Mute lobby sounds", false).describe("Silences server sounds in main lobbies");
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

    private void applyStoreAd(boolean hide) {
        ctx.tab().hideFooterLines(hide ? line -> line.toLowerCase(java.util.Locale.ROOT).contains("store.hypixel.net") : null);
        ctx.tab().hideHeaderLines(hide ? line -> line.toLowerCase(java.util.Locale.ROOT).contains("mc.hypixel.net") : null);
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
