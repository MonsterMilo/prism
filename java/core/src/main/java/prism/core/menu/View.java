package prism.core.menu;

/** What Prism's screen shows: the menu or the HUD editor. Called on the client thread by {@link MenuBridge}. */
interface View {
    void draw(int mouseX, int mouseY, int width, int height);

    void mouseClicked(int x, int y, int button);

    void mouseReleased(int x, int y, int button);

    void mouseDragged(int x, int y, int button);

    void keyTyped(char c, int key);

    /** The mouse wheel: 1 up, -1 down. */
    void scrolled(int dir);

    /** The screen closed (Esc, another screen opened, or Prism closed it). */
    void closed();
}
