package net.minecraft.util;
public class ChatComponentText implements IChatComponent {
    private final String text;
    private final ChatStyle style = new ChatStyle();
    public ChatComponentText(String text) { this.text = text; }
    public String getUnformattedText() { return getFormattedText().replaceAll("§.", ""); }
    public String getFormattedText() {
        StringBuilder b = new StringBuilder(text);
        for (IChatComponent s : siblings) b.append(s.getFormattedText());
        return b.toString();
    }
    public ChatStyle getChatStyle() { return style; }
    private final java.util.List<IChatComponent> siblings = new java.util.ArrayList<>();
    public java.util.List<IChatComponent> getSiblings() { return siblings; }
    public IChatComponent appendSibling(IChatComponent c) { siblings.add(c); return this; }
}
