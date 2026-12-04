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

    public void open(Object minecraft) throws Exception {
        open(minecraft, null);
    }

    /** Opens the menu on page {@code pageId} (null: the page shown last). */
    public void open(Object minecraft, String pageId) throws Exception {
        if (pageId != null) menu.show(pageId);
        if (minecraft == null || menu.isOpen(minecraft)) return;
        menu.open(minecraft);
    }

    /** True if any screen is open (the menu key only opens the menu while playing). */
    public boolean anyScreen(Object minecraft) { return minecraft == null || menu.anyScreen(minecraft); }

    public void close(Object minecraft) {
        if (minecraft != null && menu.isOpen(minecraft)) menu.close();
        MenuBridge.detach();
        Text.dispose();
        Icons.dispose();
        Paint.dispose();
    }
}
