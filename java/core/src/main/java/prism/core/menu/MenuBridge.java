package prism.core.menu;

/**
 * Static entry points for the generated screen class. Everything is forwarded to the open
 * {@link View} (the menu or the HUD editor). If Prism has stopped meanwhile (and closing the screen didn't happen), keys go to the
 * game's own screen code, so Esc still closes it.
 */
public final class MenuBridge {
    private MenuBridge() {}

    private static volatile View menu;

    static void attach(View m) { menu = m; }

    /** The view on screen now, or null. */
    static View attached() { return menu; }

    static void detach() { menu = null; }

    public static void draw(int mouseX, int mouseY, float partialTicks, int width, int height) {
        View m = menu;
        if (m != null) m.draw(mouseX, mouseY, width, height);
    }

    public static void mouseClicked(int x, int y, int button) {
        View m = menu;
        if (m != null) m.mouseClicked(x, y, button);
    }

    public static void mouseReleased(int x, int y, int button) {
        View m = menu;
        if (m != null) m.mouseReleased(x, y, button);
    }

    public static void mouseDragged(int x, int y, int button) {
        View m = menu;
        if (m != null) m.mouseDragged(x, y, button);
    }

    /** False when there's no menu: the screen then lets the game handle the key. */
    public static boolean keyTyped(char c, int key) {
        View m = menu;
        if (m == null) return false;
        m.keyTyped(c, key);
        return true;
    }

    public static void mouseInput() {
        View m = menu;
        if (m == null) return;
        int wheel;
        try {
            wheel = org.lwjgl.input.Mouse.getEventDWheel();
        } catch (Throwable t) {
            return;
        }
        if (wheel != 0) m.scrolled(wheel > 0 ? 1 : -1);
    }

    public static void closed() {
        View m = menu;
        if (m != null) m.closed();
    }
}
