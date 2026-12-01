package net.minecraft.client.gui;

/** The chat box: Enter sends the line, then the chat closes. */
public class GuiChat extends GuiScreen {
    public void enter(String line) {
        sendChatMessage(line);
        mc.displayGuiScreen(null);
    }
}
