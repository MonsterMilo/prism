package prism.core;


import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;

import prism.api.Logger;
import prism.api.PluginInfo;
import prism.api.event.KeyEvent;
import prism.api.settings.Setting;
import prism.api.event.ShutdownEvent;
import prism.core.hook.GameHooks;
import prism.core.hook.Hooks;
import prism.core.net.Connections;

/**
 * Started by the native agent once the game's classes are loaded.
 * Layout of the Prism folder (home): bin/ (agent + core), plugins/, config/, data/, logs/, cache/.
 */
public final class Prism {

    public static final String VERSION = "0.53.0";

    private static final AtomicBoolean running = new AtomicBoolean();
    /** Set while any Prism core runs in this game, so a second copy (another class loader) never starts. */
    private static final String RUNNING_PROPERTY = "prism.core.running";
    private static Bus bus;
    private static volatile PluginManager plugins;
    private static Hooks hooks;
    private static Connections connections;
    private static Thread shutdownHook;
    private static volatile MenuService menu;
    private static volatile prism.core.menu.HudService hud;
    private static volatile AlertService alerts;
    private static volatile SourceService sources;
    private static PluginSettings coreSettings;
    /** Menu tints drawn slot by slot (where the hook before the menu's labels has no spot, as on Lunar). */
    private static volatile boolean slotTints;

    private Prism() {}

    /**
     * @param home      the Prism folder
     * @param mappings  "mcp", "srg" or "notch"
     * @param minecraft the game's Minecraft class
     * @return null when started, else why it failed
     */
    public static String start(String home, String mappings, Class<?> minecraft) {
        if (!running.compareAndSet(false, true)) return "already running";
        if (System.getProperties().putIfAbsent(RUNNING_PROPERTY, VERSION) != null) {
            running.set(false);
            return "another Prism (" + System.getProperty(RUNNING_PROPERTY) + ") is already running in this game";
        }
        try {
            Path dir = Paths.get(home);
            CoreLog.open(dir.resolve("logs"));
            Logger log = CoreLog.forSource("core");
            log.info("Prism " + VERSION + " starting (" + mappings + " names, Java "
                    + System.getProperty("java.version") + ")");
            ClientThread.init(minecraft);
            // injected at the launcher/loading screen: wait for the game object to exist
            for (int i = 0; i < 600 && ClientThread.minecraft() == null; i++) Thread.sleep(100);
            if (ClientThread.minecraft() == null) log.warn("Minecraft instance not found yet; continuing");
            Tasks.start();
            bus = new Bus();
            GameImpl game = new GameImpl(mappings, minecraft.getClassLoader());
            hooks = new Hooks(minecraft.getClassLoader(), mappings, CoreLog.forSource("hooks"), dir.resolve("cache").resolve("boot"));
            Bus b = bus;
            connections = new Connections(new Connections.Poster() {
                public <E> E post(E event) { return b.post(event); }

                public boolean listens(Class<?> type) { return b.hasListeners(type); }
            }, CoreLog.forSource("network"), mappings);
            Connections conns = connections;
            CommandRegistry commands = new CommandRegistry(game);
            ChatService chat = new ChatService(mappings, minecraft.getClassLoader(), bus, commands);
            game.chatService(chat);
            chat.myNames(() -> {
                prism.api.game.LocalPlayer me = game.player();
                if (me == null) return java.util.Collections.emptyList();
                String shown = me.shownName() == null ? "" : me.shownName().replaceAll("\u00A7.", "");
                return java.util.Arrays.asList(me.name(), shown);
            });
            TabService tabService = new TabService(CoreLog.forSource("tab"));
            prism.core.game.TabRenderer tabRenderer = new prism.core.game.TabRenderer(mappings, minecraft.getClassLoader(),
                    ClientThread::minecraft, CoreLog.forSource("tab"));
            NametagService nametags = new NametagService();
            prism.core.game.NametagRenderer nametagRenderer = new prism.core.game.NametagRenderer(mappings, minecraft.getClassLoader(),
                    ClientThread::minecraft, CoreLog.forSource("nametags"));
            prism.core.game.NametagRenderer.Model nametagModel = new prism.core.game.NametagRenderer.Model() {
                public java.util.List<String> above(java.util.UUID player) { return nametags.above(player); }
                public boolean any() { return nametags.any(); }
            };
            MenuHooks menus = new MenuHooks(game, bus, mappings, minecraft.getClassLoader());
            prism.core.game.ChatBoxImpl chatBox = new prism.core.game.ChatBoxImpl(mappings, minecraft.getClassLoader(),
                    ClientThread::minecraft, ClientThread::run, CoreLog.forSource("chat"));
            game.chatBox(chatBox);
            Bus.Owned coreEvents = bus.owned("prism");
            prism.core.game.ControlsImpl controls = new prism.core.game.ControlsImpl(mappings, minecraft.getClassLoader(),
                    ClientThread::minecraft, ClientThread::run, conns::send, game::itemOf,
                    w -> coreEvents.on(prism.api.event.PacketSendEvent.class, e -> w.accept(e.name()))::cancel,
                    game::checkClientThread, CoreLog.forSource("controls"));
            game.controls(controls);
            coreEvents.on(prism.api.event.PacketReceiveEvent.class, controls::received);
            TabComplete tab = new TabComplete(commands,
                    prism.core.game.Remap.packetClass(mappings, "net.minecraft.network.play.server.S3APacketTabComplete"),
                    minecraft.getClassLoader(), conns::receive, ClientThread::run, CoreLog.forSource("commands"));
            coreEvents.on(prism.api.event.PacketSendEvent.class, tab::sent);
            coreEvents.on(prism.api.event.PacketReceiveEvent.class, tab::received);
            coreEvents.on(prism.api.event.ConnectEvent.class, e -> controls.worldChanged());
            coreEvents.on(prism.api.event.DisconnectEvent.class, e -> controls.worldChanged());
            HookWatch watch = new HookWatch(hooks, CoreLog.forSource("hooks"));
            GameHooks.register(hooks, new GameHooks.Target() {
                public <E> E post(E event) { return b.post(event); }
                public int[] screenSize(float partialTicks) { return game.drawImpl().screenSize(); }
                public void channelActive(Object manager, Object ctx) { conns.onChannelActive(manager, ctx); }
                public void tick() {
                    watch.ticked();
                    ClientThread.markTick();
                    chatBox.tick();
                    controls.tick();
                }

                public void frame() {
                    watch.frame();
                    controls.frame();
                }
                public boolean chatReceived(Object packet) { return chat.received(packet); }
                public boolean chatSending(Object[] args) { return chat.sending(args); }
                public boolean chatTyped(Object screen, String message, boolean addToChat) {
                    return chat.typed(screen, message, addToChat);
                }
                public boolean tabList(Object overlay, int width, Object scoreboard, Object objective) {
                    return tabRenderer.render(overlay, width, scoreboard, objective, tabService);
                }
                public void label(Object render, Object entity, String text, double x, double y, double z, int max) {
                    nametagRenderer.label(render, entity, text, x, y, z, max, nametagModel);
                }
                private boolean linesDrawn;

                public void beforeWeather(float partialTicks) {
                    nametagRenderer.world(partialTicks, nametagModel);
                    linesDrawn = true;
                }

                public void worldDrawn(float partialTicks) {
                    // only when a client has no weather call to draw them before (behind walls they'd show bright)
                    if (!linesDrawn) nametagRenderer.world(partialTicks, nametagModel);
                    linesDrawn = false;
                }

                public void menuDrawn(Object screen) { menus.drawn(screen); }

                public void menuSlotDrawn(Object screen, Object slot) {
                    if (slotTints) menus.slotDrawn(screen, slot);
                }

                public boolean menuClicked(Object[] args) { return menus.clicked(args); }

                public prism.core.game.ChatBoxImpl chatBox() { return chatBox; }

                public void chatScreenDrawn(int mouseX, int mouseY) {
                    if (!b.hasListeners(prism.api.event.ChatScreenDrawEvent.class)) return;
                    int[] size = game.drawImpl().screenSize();
                    b.post(new prism.api.event.ChatScreenDrawEvent(mouseX, mouseY, size[0], size[1]));
                }

                public boolean chatScreenClicked(int x, int y, int button) {
                    return b.hasListeners(prism.api.event.ChatScreenClickEvent.class)
                            && b.post(new prism.api.event.ChatScreenClickEvent(x, y, button)).isCancelled();
                }

                public boolean chatScreenKey(char c, int key) {
                    return b.hasListeners(prism.api.event.ChatScreenKeyEvent.class)
                            && b.post(new prism.api.event.ChatScreenKeyEvent(c, key)).isCancelled();
                }
            });
            log.info("hooks placed: " + hooks.install());
            // faces move each line's text: without the hook before it's drawn (Lunar draws the chat its own way) there are none
            chatBox.facesAvailable(hooks.placed("chat-draw-text"));
            slotTints = !hooks.placed("menu-draw") && hooks.placed("menu-slot");
            conns.attachCurrent(ClientThread.minecraft());
            plugins = new PluginManager(dir, Prism.class.getClassLoader(), bus, game, connections, commands);
            coreSettings = new PluginSettings(new PluginInfo("prism", "Prism", VERSION, "", "", "", ""), dir.resolve("config"),
                    CoreLog.forSource("settings"), PluginManager.CORE_SETTINGS);
            prism.api.settings.Section menuSection = coreSettings.section("menu", "Menu");
            Setting<Integer> menuKey = menuSection.key("key", "Menu key", 157).describe("Opens this menu");
            String[] themes = prism.core.menu.Menus.themes();
            Setting<String> theme = menuSection.choice("theme", "Theme", "Classic", themes).describe("The menu's colours");
            String[] layouts = prism.core.menu.MenuModel.LAYOUTS;
            Setting<String> layout = menuSection.choice("layout", "Layout", layouts[0], layouts)
                    .describe("A window in the middle, or a drawer on the right");
            Setting<Integer> opacity = menuSection.slider("opacity", "Background opacity", 94, 50, 100)
                    .describe("How solid the menu is");
            Setting<Boolean> pluginMessages = coreSettings.section("chat", "Chat")
                    .toggle("pluginMessages", "Plugin messages", true)
                    .describe("Shows \"Loaded\" and similar lines in chat");
            prism.api.settings.Section hudSection = coreSettings.section("hud", "HUD")
                    .describe("Prism's and plugins' pieces on screen");
            Setting<Integer> hudKey = hudSection.key("key", "HUD editor key", 0).describe("Opens the HUD editor");
            prism.core.menu.HudService hudService = new prism.core.menu.HudService(dir.resolve("config"), theme::get, mappings,
                    minecraft, ClientThread::minecraft, CoreLog.forSource("hud"));
            hud = hudService;
            hudService.opener(() -> ClientThread.nextTick(() -> {
                try {
                    hudService.openEditor(ClientThread.minecraft());
                } catch (Throwable t) {
                    CoreLog.forSource("hud").error("can't open the HUD editor", t);
                }
            }));
            hudService.later(r -> ClientThread.nextTick(r));
            hudSection.button("edit", "Edit HUD", hudService::openEditorLater).describe("Move, resize and hide pieces");
            prism.api.settings.Section alertSection = coreSettings.section("alerts", "Alert cards")
                    .describe("Each plugin's page picks where its alerts go");
            Setting<String> alertStyle = alertSection.choice("style", "Style", "Normal", "Normal", "Compact")
                    .describe("Compact puts each card on one line");
            Setting<Integer> alertMax = alertSection.slider("onScreen", "On screen", 3, 1, 6).describe("Most cards at once");
            Setting<Integer> alertSeconds = alertSection.slider("seconds", "Seconds", 8, 2, 30).describe("How long a card shows");
            AlertService alertService = new AlertService(alertStyle::get, alertMax::get, alertSeconds::get, (line, hover, buttons) -> game.chat(line, hover, buttons), game::sendChat,
                    new Sounds(mappings, minecraft.getClassLoader(), CoreLog.forSource("alerts")), CoreLog.forSource("alerts"));
            alerts = alertService;
            alertService.names(game::name);
            alertSection.button("test", "Test", alertService::test).describe("Shows a sample alert");
            hudService.owned("prism", CoreLog.forSource("alerts"))
                    .add("cards", "Alert cards", AlertService.ANCHOR, 4, 4, alertService.piece());
            SourceService sourceService = new SourceService(dir.resolve("config"), CoreLog.forSource("sources"));
            sources = sourceService;
            coreSettings.flush();
            plugins.coreSettings(coreSettings);
            plugins.hud(hudService);
            plugins.alerts(alertService);
            plugins.sources(sourceService);
            plugins.tab(tabService);
            plugins.nametags(nametags);
            plugins.hypixel(new HypixelService(game, connections, bus, CoreLog.forSource("hypixel")));
            // titles ("VICTORY!"): read on the network thread, posted on the client thread
            prism.core.game.Titles titles = new prism.core.game.Titles(mappings, minecraft.getClassLoader());
            Bus b2 = bus;
            java.util.concurrent.atomic.AtomicBoolean titleFailed = new java.util.concurrent.atomic.AtomicBoolean();
            bus.owned("prism").on(prism.api.event.PacketReceiveEvent.class, e -> {
                if (!"S45PacketTitle".equals(e.name()) || titleFailed.get()) return;
                try {
                    prism.api.event.TitleEvent t = titles.read(e.packet());
                    if (t != null) ClientThread.run(() -> b2.post(t));
                } catch (Exception ex) {
                    titleFailed.set(true);
                    CoreLog.forSource("core").error("can't read titles on this client", ex);
                }
            });
            plugins.showMessages(pluginMessages::get);
            Catalog catalog = new Catalog(dir.resolve("plugins"), CoreLog.forSource("catalog"));
            MenuService m = new MenuService(plugins, coreSettings, catalog, menuKey, hudKey, hudService, opacity, theme, layout,
                    sourceService, mappings, minecraft);
            menu = m;
            Bus.Owned own = bus.owned("prism");
            own.on(KeyEvent.class, m::onKey);
            own.on(prism.api.event.TickEvent.class, e -> {
                m.tick();
                game.readColours();
            });
            own.on(prism.api.event.ChatReceiveEvent.class, e -> {
                if (e.type() == prism.api.event.ChatReceiveEvent.Type.ACTION_BAR && !e.isCancelled()) chatBox.serverActionBar();
            });
            own.on(prism.api.event.RenderOverlayEvent.class, e -> hudService.drawOverlay(e.width(), e.height()));
            PrismCommand.register(commands, plugins, catalog, VERSION, mappings, m::open, hudService::openEditorLater,
                    () -> hooks.writeReport(dir.resolve("logs"), VERSION));   // before plugins can claim /prism
            plugins.start();
            shutdownHook = new Thread(Prism::exit, "Prism Shutdown");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            log.info("started with " + plugins.plugins().size() + " plugin(s)");
            return null;
        } catch (Throwable t) {
            CoreLog.write("ERROR", "core", "start failed", t);
            // undo whatever got started: the agent drops this core next
            teardown(CoreLog.forSource("core"));
            running.set(false);
            return t.toString();
        }
    }

    /** Disables every plugin and stops Prism's threads. Called by the agent on unload and at game exit. */
    public static void stop() {
        if (!running.compareAndSet(true, false)) return;
        Logger log = CoreLog.forSource("core");
        log.info("stopping");
        teardown(log);
        log.info("stopped");
        CoreLog.close();
    }

    /**
     * At game exit (a JVM shutdown hook): plugins get onDisable and settings are saved, for at most
     * 3 seconds, so a plugin that waits for the client thread (which is inside System.exit and never
     * comes back) can't keep the game's process alive. The rest goes with the process.
     */
    private static void exit() {
        if (!running.compareAndSet(true, false)) return;
        Logger log = CoreLog.forSource("core");
        log.info("game closing");
        Thread t = new Thread(() -> {
            try {
                if (bus != null) bus.post(new ShutdownEvent());
                if (plugins != null) plugins.stop();
            } catch (Throwable x) {
                log.error("stop failed", x);
            }
            try {
                if (coreSettings != null) coreSettings.close();
            } catch (Throwable x) {
                log.error("saving settings failed", x);
            }
        }, "Prism Exit");
        t.setDaemon(true);
        t.start();
        try {
            t.join(3000);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) log.warn("plugins took too long to stop at exit");
        CoreLog.close();
    }

    /** Stops whatever is running, in reverse order; safe to call with only part of Prism started. */
    private static void teardown(Logger log) {
        try {
            if (menu != null) menu.closeAndWait();   // its screen class goes away with the core
        } catch (Throwable t) {
            log.error("closing the menu failed", t);
        }
        menu = null;
        try {
            prism.core.menu.HudService h = hud;
            if (h != null) {
                java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                ClientThread.run(() -> {
                    try {
                        h.closeEditor(ClientThread.minecraft());
                    } finally {
                        done.countDown();
                    }
                });
                done.await(1, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (Throwable t) {
            log.error("closing the HUD editor failed", t);
        }
        hud = null;
        try {
            if (bus != null) bus.post(new ShutdownEvent());
            if (plugins != null) plugins.stop();
        } catch (Throwable t) {
            log.error("stop failed", t);
        }
        if (alerts != null) alerts.close();
        alerts = null;
        if (sources != null) sources.close();
        sources = null;
        // hooks first: after this no new connection can get a packet handler
        try {
            if (hooks != null) hooks.uninstall();
        } catch (Throwable t) {
            log.error("removing hooks failed", t);
        }
        hooks = null;
        try {
            if (connections != null) connections.stop();
        } catch (Throwable t) {
            log.error("removing packet handlers failed", t);
        }
        connections = null;
        try {
            if (coreSettings != null) coreSettings.close();
        } catch (Throwable t) {
            log.error("saving settings failed", t);
        }
        coreSettings = null;
        Tasks.stop();
        if (shutdownHook != null && Thread.currentThread() != shutdownHook) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {   // JVM already shutting down
            }
        }
        shutdownHook = null;
        bus = null;
        plugins = null;
        System.getProperties().remove(RUNNING_PROPERTY);
    }

    public static boolean isRunning() { return running.get(); }
}
