package net.minecraft.util;
public class ChatComponentText implements IChatComponent {
    private final String text;
    private final ChatStyle style = new ChatStyle();
    public ChatComponentText(String text) { this.text = text; }
    public String getUnformattedText() { return text.replaceAll("§.", ""); }
    public String getFormattedText() { return text; }
    public ChatStyle getChatStyle() { return style; }
}
