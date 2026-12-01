package prism.core.menu;

/**
 * Static entry points for the generated screen class. Everything is forwarded to the open
 * {@link Menu}; if Prism has stopped meanwhile, the screen closes itself.
 */
public final class MenuBridge {
    private MenuBridge() {}

    private static volatile Menu menu;

    static void attach(Menu m) { menu = m; }

    static void detach() { menu = null; }

    public static void draw(int mouseX, int mouseY, float partialTicks, int width, int height) {
        Menu m = menu;
        if (m != null) m.draw(mouseX, mouseY, width, height);
    }

    public static void mouseClicked(int x, int y, int button) {
        Menu m = menu;
        if (m != null) m.mouseClicked(x, y, button);
    }

    public static void mouseReleased(int x, int y, int button) {
        Menu m = menu;
        if (m != null) m.mouseReleased(x, y, button);
    }

    public static void mouseDragged(int x, int y, int button) {
        Menu m = menu;
        if (m != null) m.mouseDragged(x, y, button);
    }

    public static void keyTyped(char c, int key) {
        Menu m = menu;
        if (m != null) m.keyTyped(c, key);
    }

    public static void mouseInput() {
        Menu m = menu;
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
        Menu m = menu;
        if (m != null) m.closed();
    }
}
