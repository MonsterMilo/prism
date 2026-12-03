package net.minecraft.client.gui;

/** The chat box: typed keys go into the input field, Enter sends the line, then the chat closes. */
public class GuiChat extends GuiScreen {
    protected GuiTextField inputField = new GuiTextField();

    public void enter(String line) {
        sendChatMessage(line);
        mc.displayGuiScreen(null);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        Gui.drawRect(2, height - 14, width - 2, height - 2, Integer.MIN_VALUE);   // the input box
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws java.io.IOException {
        System.out.println("GAME CHAT CLICK " + mouseX + "," + mouseY);
        mc.ingameGUI.getChatGUI().getChatComponent(mc.mouseXRaw(), mc.mouseYRaw());
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws java.io.IOException {
        if (keyCode == 1) mc.displayGuiScreen(null);
        else if (keyCode == 28) {
            String s = inputField.getText().trim();
            if (!s.isEmpty()) sendChatMessage(s);
            mc.displayGuiScreen(null);
        } else if (keyCode == 14) {
            String s = inputField.getText();
            if (!s.isEmpty()) inputField.setText(s.substring(0, s.length() - 1));
        } else if (typedChar != 0) inputField.setText(inputField.getText() + typedChar);
    }
}
