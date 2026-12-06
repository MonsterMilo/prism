package net.minecraft.client.gui;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;

/** Like 1.8.9's chat box: every message in chatLines, its wrapped lines in drawnChatLines (newest first). */
public class GuiNewChat extends Gui {
    private final List<String> sentMessages = new ArrayList<>();
    private final List<ChatLine> chatLines = new ArrayList<>();
    private final List<ChatLine> drawnChatLines = new ArrayList<>();
    private int scrollPos;
    private boolean isScrolled;
    /** While true, each drawn line, face and hover is printed (the chat tests). */
    public static boolean log, drawing;

    public void addToSentMessages(String message) {
        System.out.println("GAME HISTORY " + message);
        sentMessages.add(message);
    }

    public void printChatMessage(IChatComponent c) {
        net.minecraft.event.HoverEvent h = c.getChatStyle().getChatHoverEvent();
        String hover = h == null ? "" : " HOVER{" + h.getValue().getFormattedText().replace("\n", "|") + "}";
        for (IChatComponent s : c.getSiblings()) {   // buttons: their text, hover and command
            net.minecraft.event.ClickEvent k = s.getChatStyle().getChatClickEvent();
            net.minecraft.event.HoverEvent sh = s.getChatStyle().getChatHoverEvent();
            if (k != null) hover += " BUTTON{" + s.getFormattedText().trim() + "|" + (sh == null ? "" : sh.getValue().getFormattedText()) + "|" + k.getAction() + " " + k.getValue() + "}";
        }
        System.out.println("CHAT[" + Thread.currentThread().getName() + "]: " + c.getFormattedText() + hover);
        printChatMessageWithOptionalDeletion(c, 0);
    }

    /** A server message, shown without printing (the test reads GAME CHAT for those). */
    public void serverLine(IChatComponent c) { printChatMessageWithOptionalDeletion(c, 0); }

    public void printChatMessageWithOptionalDeletion(IChatComponent c, int id) {
        setChatLine(c, id, Minecraft.getMinecraft().ingameGUI.getUpdateCounter(), false);
    }

    private void setChatLine(IChatComponent c, int id, int counter, boolean displayOnly) {
        if (id != 0) deleteChatLine(id);
        boolean open = getChatOpen();
        for (String part : c.getFormattedText().split("\n")) {   // wrapping: one line per \n here
            if (open && scrollPos > 0) { isScrolled = true; scroll(1); }
            drawnChatLines.add(0, new ChatLine(counter, new ChatComponentText(part), id));
        }
        while (drawnChatLines.size() > 100) drawnChatLines.remove(drawnChatLines.size() - 1);
        if (!displayOnly) {
            chatLines.add(0, new ChatLine(counter, c, id));
            while (chatLines.size() > 100) chatLines.remove(chatLines.size() - 1);
        }
    }

    public void resetScroll() {
        scrollPos = 0;
        isScrolled = false;
    }

    public void refreshChat() {
        drawnChatLines.clear();
        resetScroll();
        for (int i = chatLines.size() - 1; i >= 0; i--) {
            ChatLine l = chatLines.get(i);
            setChatLine(l.getChatComponent(), l.getChatLineID(), l.getUpdatedCounter(), true);
        }
    }

    public void deleteChatLine(int id) {
        drawnChatLines.removeIf(l -> l.getChatLineID() == id);
        chatLines.removeIf(l -> l.getChatLineID() == id);
    }

    public void scroll(int amount) { scrollPos = Math.max(0, scrollPos + amount); }

    public void drawChat(int updateCounter) {
        int lines = getLineCount();
        boolean open = getChatOpen();
        if (drawnChatLines.isEmpty()) return;
        float scale = getChatScale();
        int width = (int) Math.ceil(getChatWidth() / scale);
        if (log) System.out.println("GAME CHATFRAME");
        GlStateManager.pushMatrix();
        GlStateManager.translate(2.0F, 20.0F, 0.0F);
        GlStateManager.scale(scale, scale, 1.0F);
        drawing = true;
        for (int i = 0; i + scrollPos < drawnChatLines.size() && i < lines; i++) {
            ChatLine line = drawnChatLines.get(i + scrollPos);
            int age = updateCounter - line.getUpdatedCounter();
            if (age >= 200 && !open) continue;
            int y = -i * 9;
            drawRect(0, y - 9, width + 4, y, 0x40000000);
            Minecraft.getMinecraft().fontRendererObj.drawStringWithShadow(line.getChatComponent().getFormattedText(), 0f, (float) (y - 8), 0xFFFFFF);
        }
        if (open) Gui.drawRect(-2, -drawnChatLines.size() * 9, 0, 0, 0x80CCCCCC);   // the scroll bar
        drawing = false;
        GlStateManager.popMatrix();
    }

    public boolean getChatOpen() { return Minecraft.getMinecraft().currentScreen instanceof GuiChat; }
    public int getLineCount() { return getChatOpen() ? 20 : 10; }
    public float getChatScale() { return 1.0F; }
    public int getChatWidth() { return 320; }

    /** Like 1.8.9: the line under the mouse (screen pixels), then the part of it under mouseX. */
    public IChatComponent getChatComponent(int mouseX, int mouseY) {
        if (!getChatOpen()) return null;
        int factor = new ScaledResolution(Minecraft.getMinecraft()).getScaleFactor();
        int x = mouseX / factor - 3, y = mouseY / factor - 27;
        if (x < 0 || y < 0) return null;
        int row = y / 9 + scrollPos;
        if (row >= drawnChatLines.size()) return null;
        IChatComponent c = drawnChatLines.get(row).getChatComponent();
        if (log) System.out.println("GAME CHAT HOVER x=" + x + " " + c.getFormattedText());
        return x < Minecraft.getMinecraft().fontRendererObj.getStringWidth(c.getFormattedText()) ? c : null;
    }
}
