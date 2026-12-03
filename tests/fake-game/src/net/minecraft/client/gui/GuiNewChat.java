package net.minecraft.client.gui;
import net.minecraft.util.IChatComponent;
public class GuiNewChat {
    public void addToSentMessages(String message) { System.out.println("GAME HISTORY " + message); }
    public void printChatMessage(IChatComponent c) {
        net.minecraft.event.HoverEvent h = c.getChatStyle().getChatHoverEvent();
        String hover = h == null ? "" : " HOVER{" + h.getValue().getFormattedText().replace("\n", "|") + "}";
        System.out.println("CHAT[" + Thread.currentThread().getName() + "]: " + c.getFormattedText() + hover);
    }
}
