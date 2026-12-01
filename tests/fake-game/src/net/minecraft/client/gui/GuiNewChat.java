package net.minecraft.client.gui;
import net.minecraft.util.IChatComponent;
public class GuiNewChat {
    public void addToSentMessages(String message) { System.out.println("GAME HISTORY " + message); }
    public void printChatMessage(IChatComponent c) {
        System.out.println("CHAT[" + Thread.currentThread().getName() + "]: " + c.getFormattedText());
    }
}
