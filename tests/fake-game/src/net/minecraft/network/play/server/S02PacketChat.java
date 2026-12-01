package net.minecraft.network.play.server;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;
public class S02PacketChat implements net.minecraft.network.Packet {
    private IChatComponent chatComponent;
    private byte type;
    public S02PacketChat(String text) { this(new ChatComponentText(text), (byte) 0); }
    public S02PacketChat(IChatComponent c, byte type) { this.chatComponent = c; this.type = type; }
    public IChatComponent getChatComponent() { return chatComponent; }
    public byte getType() { return type; }
    public String getText() { return chatComponent.getUnformattedText(); }
}
