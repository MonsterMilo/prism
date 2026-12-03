package net.minecraft.client.gui;
import net.minecraft.util.IChatComponent;
public class ChatLine {
    private final int updateCounterCreated;
    private final IChatComponent lineString;
    private final int chatLineID;
    public ChatLine(int counter, IChatComponent line, int id) { updateCounterCreated = counter; lineString = line; chatLineID = id; }
    public IChatComponent getChatComponent() { return lineString; }
    public int getUpdatedCounter() { return updateCounterCreated; }
    public int getChatLineID() { return chatLineID; }
}
