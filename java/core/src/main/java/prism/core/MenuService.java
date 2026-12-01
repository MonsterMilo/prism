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
    private final prism.api.settings.Setting<Integer> menuKey, opacity;
    private final prism.api.settings.Setting<String> theme;
    private final Menus menus;
    private final Logger log = CoreLog.forSource("menu");

    MenuService(PluginManager plugins, PluginSettings core, prism.api.settings.Setting<Integer> menuKey,
                prism.api.settings.Setting<Integer> opacity, prism.api.settings.Setting<String> theme, String mappings, Class<?> minecraftClass) {
        this.plugins = plugins;
        this.core = core;
        this.menuKey = menuKey;
        this.opacity = opacity;
        this.theme = theme;
        this.menus = new Menus(this, mappings, minecraftClass, log);
    }

    /** The menu key, when the game passes it on: keeps it from the game's own keybinds. */
    void onKey(KeyEvent e) {
        if (e.key() == 0 || e.key() != menuKey.get()) return;
        e.cancel();
        if (e.pressed()) open();
    }

    private boolean keyWasDown;
    private boolean keyboardMissing;

    /**
     * Every tick: the menu key is also read straight from the keyboard, because clients may keep some
     * keys from the game (Lunar opens its own menu on Right Shift and never passes that key on).
     */
    void tick() {
        int key = menuKey.get();
        if (key <= 0 || keyboardMissing) return;
        boolean down;
        try {
            down = org.lwjgl.input.Keyboard.isKeyDown(key);
        } catch (Throwable t) {   // no LWJGL 2 keyboard on this client: key events only
            keyboardMissing = true;
            log.warn("can't read the keyboard: " + t);
            return;
        }
        boolean pressed = down && !keyWasDown;
        keyWasDown = down;
        if (pressed && !menus.anyScreen(ClientThread.minecraft())) open();
    }

    /** Opens the menu on the next tick (after the chat a command was typed in has closed). */
    void open() {
        ClientThread.nextTick(() -> {
            try {
                menus.open(ClientThread.minecraft());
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

    @Override
    public List<Page> pages() {
        List<Page> out = new ArrayList<>();
        out.add(new CorePage());
        for (PluginManager.State s : plugins.states()) out.add(new PluginPage(s));
        return out;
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
    }

    private final class PluginPage implements Page {
        private final PluginManager.State s;

        PluginPage(PluginManager.State s) { this.s = s; }

        @Override public String id() { return s.info == null ? "file:" + s.file : s.info.id(); }
        @Override public String title() { return s.name(); }

        @Override
        public String subtitle() {
            if (s.info == null) return s.file;
            String v = "Version " + s.info.version();
            return s.info.description().isEmpty() ? v : s.info.description() + "  ·  " + v;
        }

        @Override public boolean toggleable() { return s.info != null; }
        @Override public boolean enabled() { return s.enabled; }
        @Override public String error() { return s.error; }

        @Override
        public void setEnabled(boolean on) {
            if (s.info == null) return;
            // starting a plugin can take a moment: not on the render thread
            Thread t = new Thread(() -> {
                try {
                    plugins.setEnabled(s.info.id(), on);
                } catch (Throwable e) {
                    log.error("switching " + s.name() + " failed", e);
                }
            }, "Prism Toggle");
            t.setDaemon(true);
            t.start();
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
    }
}
