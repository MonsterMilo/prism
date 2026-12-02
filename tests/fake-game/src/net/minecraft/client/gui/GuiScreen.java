package net.minecraft.client.gui;

import net.minecraft.client.Minecraft;

/** Like 1.8.9's GuiScreen with Forge: sendChatMessage runs Forge client commands before the server sees it. */
public class GuiScreen {
    protected Minecraft mc;
    public int width, height;

    public void setWorldAndResolution(Minecraft mc, int width, int height) {
        this.mc = mc;
        this.width = width;
        this.height = height;
    }

    public void drawScreen(int mouseX, int mouseY, float partialTicks) {}
    protected void keyTyped(char typedChar, int keyCode) throws java.io.IOException {
        if (keyCode == 1) mc.displayGuiScreen(null);
    }
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws java.io.IOException {}
    protected void mouseReleased(int mouseX, int mouseY, int state) {}
    protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton, long timeSinceLastClick) {}
    public void handleMouseInput() throws java.io.IOException {}
    public boolean doesGuiPauseGame() { return true; }
    public void onGuiClosed() {}

    public void sendChatMessage(String msg) { sendChatMessage(msg, true); }

    public void sendChatMessage(String msg, boolean addToChat) {
        if (addToChat) mc.ingameGUI.getChatGUI().addToSentMessages(msg);
        // a Forge mod's client command (like the old PrismUI mod's /prism)
        if (msg.equals("/prism") || msg.startsWith("/prism ")) {
            System.out.println("FORGE MOD COMMAND " + msg);
            return;
        }
        mc.thePlayer.sendChatMessage(msg);
    }

    /** Test helpers: input as the game would deliver it. */
    public void testClick(int x, int y) throws java.io.IOException {
        mouseClicked(x, y, 0);
        mouseReleased(x, y, 0);
    }

    public void testRightClick(int x, int y) throws java.io.IOException {
        mouseClicked(x, y, 1);
        mouseReleased(x, y, 1);
    }

    /** Press at (x1, y1), move to (x2, y2) in a few steps, let go. */
    public void testDrag(int x1, int y1, int x2, int y2) throws java.io.IOException {
        mouseClicked(x1, y1, 0);
        for (int i = 1; i <= 4; i++) mouseClickMove(x1 + (x2 - x1) * i / 4, y1 + (y2 - y1) * i / 4, 0, 50L * i);
        mouseReleased(x2, y2, 0);
    }

    public void testKey(char c, int key) throws java.io.IOException { keyTyped(c, key); }
}
