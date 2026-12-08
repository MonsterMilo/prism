package prism.core;

import java.util.ArrayList;
import java.util.List;

import prism.api.Logger;
import prism.api.event.KeyEvent;
import prism.api.settings.Settings;
import prism.core.menu.MenuModel;
import prism.core.menu.Menus;

/** Connects the in-game menu to the plugins and Prism's own settings; opens it on the menu key. */
final class MenuService implements MenuModel {
    private final PluginManager plugins;
    private final PluginSettings core;
    private final Catalog catalog;
    private final prism.api.settings.Setting<Integer> menuKey, hudKey, opacity;
    private final prism.core.menu.HudService hud;
    private final prism.api.settings.Setting<String> theme, layout;
    private final Menus menus;
    private final SourceService sources;
    private final Logger log = CoreLog.forSource("menu");

    MenuService(PluginManager plugins, PluginSettings core, Catalog catalog, prism.api.settings.Setting<Integer> menuKey,
                prism.api.settings.Setting<Integer> hudKey, prism.core.menu.HudService hud, prism.api.settings.Setting<Integer> opacity, prism.api.settings.Setting<String> theme,
                prism.api.settings.Setting<String> layout, SourceService sources, String mappings, Class<?> minecraftClass) {
        this.plugins = plugins;
        this.sources = sources;
        this.core = core;
        this.catalog = catalog;
        this.menuKey = menuKey;
        this.hudKey = hudKey;
        this.hud = hud;
        this.opacity = opacity;
        this.theme = theme;
        this.layout = layout;
        this.menus = new Menus(this, mappings, minecraftClass, log);
    }

    /** The menu and HUD editor keys, when the game passes them on: kept from the game's own keybinds. */
    void onKey(KeyEvent e) {
        if (e.key() == 0) return;
        if (e.key() == menuKey.get()) {
            e.cancel();
            if (e.pressed()) open();
        } else if (e.key() == hudKey.get()) {
            e.cancel();
            if (e.pressed()) hud.openEditorLater();
        }
    }

    private boolean menuWasDown, hudWasDown;
    private boolean keyboardMissing;

    /**
     * Every tick: the keys are also read straight from the keyboard, because clients may keep some
     * keys from the game (Lunar opens its own menu on Right Shift and never passes that key on).
     */
    void tick() {
        if (keyboardMissing) return;
        try {
            int key = menuKey.get();
            boolean down = key > 0 && org.lwjgl.input.Keyboard.isKeyDown(key);
            boolean menuPressed = down && !menuWasDown;
            menuWasDown = down;
            key = hudKey.get();
            down = key > 0 && org.lwjgl.input.Keyboard.isKeyDown(key);
            boolean hudPressed = down && !hudWasDown;
            hudWasDown = down;
            if (menuPressed || hudPressed) {
                Object mc = ClientThread.minecraft();
                if (!menus.anyScreen(mc)) {
                    if (menuPressed) open();
                    else hud.openEditorLater();
                } else if (menuPressed && !menus.isOpen(mc)) {
                    log.info("menu key: not opening over " + menus.currentScreen(mc));   // for bug reports
                }
            }
        } catch (Throwable t) {   // no LWJGL 2 keyboard on this client: key events only
            keyboardMissing = true;
            log.warn("can't read the keyboard: " + t);
        }
    }

    /** Opens the menu on the next tick (after the chat a command was typed in has closed). */
    void open() { open(null); }

    /** Opens the menu on page `pageId` ({@code "catalog"} for Get plugins; null for the last one). */
    void open(String pageId) {
        ClientThread.nextTick(() -> {
            try {
                Object mc = ClientThread.minecraft();
                String result = menus.open(mc, pageId);
                log.info(result);   // for bug reports: a menu that won't open says why here
                // something closing it straight away (a client's own screen) shows up a tick later
                if ("opened".equals(result)) ClientThread.nextTick(() -> {
                    if (!menus.isOpen(mc)) log.warn("closed right after opening; now open: " + menus.currentScreen(mc));
                });
            } catch (Throwable t) {
                log.error("can't open the menu", t);
            }
        });
    }

    /** Closes the menu if it's open (Prism is stopping). Waits up to a second. */
    void closeAndWait() {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        ClientThread.run(() -> {
            try {
                menus.close(ClientThread.minecraft());
            } finally {
                done.countDown();
            }
        });
        try {
            done.await(1, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ MenuModel

    @Override public String version() { return Prism.VERSION; }
    @Override public int menuKey() { return menuKey.get(); }
    @Override public float opacity() { return opacity.get() / 100f; }
    @Override public String theme() { return theme.get(); }
    @Override public String layout() { return layout.get(); }

    @Override
    public List<Page> pages() {
        List<Page> out = new ArrayList<>();
        out.add(new CorePage());
        out.add(sourcesPage);
        for (PluginManager.State s : plugins.states()) out.add(new PluginPage(s));
        out.add(catalogPage);
        return out;
    }

    private final CatalogPage catalogPage = new CatalogPage();
    private final SourcesPage sourcesPage = new SourcesPage();

    /** Sources and keys: the web APIs plugins use, each with the player's key (shown only as set or not). */
    private final class SourcesPage implements Page {
        @Override public String id() { return SOURCES; }
        @Override public String title() { return "Sources and keys"; }
        @Override public String subtitle() { return "Your API keys, kept encrypted on this PC"; }
        @Override public boolean toggleable() { return false; }
        @Override public boolean enabled() { return true; }
        @Override public String error() { return null; }
        @Override public void setEnabled(boolean on) {}
        @Override public Settings settings() { return null; }
        @Override public void press(String key) {}
        @Override public void setText(String key, String text) {}
        @Override public List<MenuModel.SourceRow> sources() { return sources.rows(); }
        @Override public void setKey(String id, String key) { sources.setKey(id, key); }
        @Override public void setSource(String id, boolean on) { sources.setEnabled(id, on); }

        @Override
        public void testKey(String id) {
            if (id == null) sources.testAll();
            else sources.test(id);
        }
    }

    /** Get plugins: the plugins approved on the website, to install or update in one click. */
    private final class CatalogPage implements Page {
        @Override public String id() { return CATALOG; }
        @Override public String title() { return "Get plugins"; }
        @Override public String subtitle() { return "Plugins approved on the Prism website."; }
        @Override public boolean toggleable() { return false; }
        @Override public boolean enabled() { return true; }
        @Override public String error() { return null; }
        @Override public void setEnabled(boolean on) {}
        @Override public Settings settings() { return null; }
        @Override public void press(String key) {}
        @Override public void setText(String key, String text) {}

        @Override
        public String note() {
            List<Catalog.Entry> list = catalog.entries();
            if (list == null) return catalog.error() != null ? "§c" + catalog.error() : "Loading…";
            return list.isEmpty() ? "No plugins on the website yet." : null;
        }

        @Override
        public List<MenuModel.Card> cards() {
            catalog.load(false, null);   // only when stale (drawn every frame)
            List<MenuModel.Card> out = new ArrayList<>();
            List<Catalog.Entry> list = catalog.entries();
            if (list == null) return out;
            for (Catalog.Entry e : list) {
                PluginManager.State s = installedState(plugins, e.id);
                String have = s == null ? null : s.info.version();
                String just = catalog.justInstalled(e.id);
                if (just != null && (have == null || Catalog.compare(just, have) > 0)) have = just;
                String button;
                Runnable press = null;
                if (s != null && s.builtin) {
                    button = "Built in";
                } else if (catalog.installing(e.id)) {
                    button = "Installing…";
                } else if (have != null && Catalog.compare(e.version, have) <= 0) {
                    button = "Installed";
                } else if (e.needsNewerPrism()) {
                    button = "Needs Prism " + e.prism;
                } else {
                    button = have == null ? "Install" : "Update to " + e.version;
                    String file = s == null ? null : s.file;
                    press = () -> catalog.install(e, file, null);
                }
                StringBuilder sub = new StringBuilder("Version ").append(e.version);
                if (!e.author.isEmpty()) sub.append("  ·  by ").append(e.author);
                if (!e.category.isEmpty()) sub.append("  ·  ").append(e.category);
                String failed = catalog.failed(e.id);
                out.add(new MenuModel.Card(e.id, e.name, sub.toString(), e.description, button, press,
                        failed == null ? null : "Couldn't install: " + failed));
            }
            return out;
        }
    }

    /** The loaded plugin with this id, or null. */
    static PluginManager.State installedState(PluginManager plugins, String id) {
        for (PluginManager.State s : plugins.states()) if (s.info != null && s.info.id().equals(id)) return s;
        return null;
    }

    private final class CorePage implements Page {
        @Override public String id() { return "prism"; }
        @Override public String title() { return "Prism"; }
        @Override public String subtitle() { return "The menu and how Prism talks to you."; }
        @Override public boolean toggleable() { return false; }
        @Override public boolean enabled() { return true; }
        @Override public String error() { return null; }
        @Override public void setEnabled(boolean on) {}
        @Override public Settings settings() { return core; }
        @Override public void press(String key) { PluginSettings.SettingImpl<?> s = core.impl(key); if (s != null) s.press(); }
        @Override public void setText(String key, String text) { core.impl(key).setFromText(text); }
        @Override public void reset() { core.reset(); }
    }

    private final class PluginPage implements Page {
        private final PluginManager.State s;

        PluginPage(PluginManager.State s) { this.s = s; }

        @Override public String id() { return s.info == null ? "file:" + s.file : s.info.id(); }
        @Override public String title() { return s.name(); }

        @Override
        public String subtitle() {
            if (s.info == null) return s.file;
            if (s.builtin) return s.info.description();   // the sidebar's Built-in group already says it
            String v = "Version " + s.info.version();
            return s.info.description().isEmpty() ? v : s.info.description() + "  ·  " + v;
        }

        @Override public boolean toggleable() { return s.info != null; }
        @Override public boolean enabled() { return s.enabled; }
        @Override public String error() { return s.error; }
        @Override public String group() { return s.builtin ? "Built-in" : "Plugins"; }
        @Override public String icon() { return s.info == null || s.info.icon().isEmpty() ? null : s.info.icon(); }
        @Override public java.awt.image.BufferedImage iconImage() { return s.iconImage; }

        @Override
        public void setEnabled(boolean on) {
            if (s.info == null) return;
            // starting a plugin can take a moment: not on the render thread
            plugins.setEnabledLater(s.info.id(), on, result -> {
                if (result.startsWith("§c")) log.warn(result.substring(2));
            });
        }

        @Override public Settings settings() { return s.settings; }

        @Override
        public void press(String key) {
            PluginSettings.SettingImpl<?> st = s.settings == null ? null : s.settings.impl(key);
            if (st != null) st.press();
        }

        @Override
        public void setText(String key, String text) {
            PluginSettings.SettingImpl<?> st = s.settings == null ? null : s.settings.impl(key);
            if (st != null) st.setFromText(text);
        }

        @Override
        public void addSource(String key, String url) {
            if (s.settings == null) throw new IllegalArgumentException("the plugin is off");
            s.settings.addCustom(key, url);
        }

        @Override
        public Runnable remover(String key) { return s.settings == null ? null : s.settings.remover(key); }

        @Override
        public void reset() {
            if (s.settings != null) s.settings.reset();
        }
    }
}
