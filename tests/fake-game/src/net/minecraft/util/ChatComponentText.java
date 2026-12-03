package net.minecraft.util;
public class ChatComponentText implements IChatComponent {
    private final String text;
    private final ChatStyle style = new ChatStyle();
    public ChatComponentText(String text) { this.text = text; }
    public String getUnformattedText() { return text.replaceAll("§.", ""); }
    public String getFormattedText() { return text; }
    public ChatStyle getChatStyle() { return style; }
    private final java.util.List<IChatComponent> siblings = new java.util.ArrayList<>();
    public java.util.List<IChatComponent> getSiblings() { return siblings; }
}
