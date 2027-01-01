package prism.core.menu;

import prism.api.Logger;

/** The core's handle on the menu: open and close it (client thread only). */
public final class Menus {
    private final Menu menu;

    /** The theme names, for the Theme setting; the first is the default. */
    public static String[] themes() { return Theme.names(); }

    public Menus(MenuModel model, String mappings, Class<?> minecraftClass, Logger log) {
        this.menu = new Menu(model, new ScreenFactory(mappings, minecraftClass), log);
    }

    public String open(Object minecraft) throws Exception {
        return open(minecraft, null);
    }

    /** Opens the menu on page {@code pageId} (null: the page shown last). Says what happened, for the log. */
    public String open(Object minecraft, String pageId) throws Exception {
        if (pageId != null) menu.show(pageId);
        if (minecraft == null) return "no game yet";
        if (menu.isOpen(minecraft)) return "already open";
        menu.open(minecraft);
        return "opened";
    }

    /** True while the menu is the open screen. */
    public boolean isOpen(Object minecraft) { return minecraft != null && menu.isOpen(minecraft); }

    /** The open screen's class name ("nothing" if none). */
    public String currentScreen(Object minecraft) { return minecraft == null ? "no game" : menu.currentScreen(minecraft); }

    /** True if any screen is open (the menu key only opens the menu while playing). */
    public boolean anyScreen(Object minecraft) { return minecraft == null || menu.anyScreen(minecraft); }

    public void close(Object minecraft) {
        if (minecraft != null && menu.isOpen(minecraft)) menu.close();
        MenuBridge.detach();
        Text.dispose();
        Icons.dispose();
        TabIcons.dispose();
        Paint.dispose();
    }
}
