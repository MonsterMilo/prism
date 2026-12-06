package net.minecraft.util;

import net.minecraft.event.ClickEvent;
import net.minecraft.event.HoverEvent;

/** Like Minecraft's: a chat line's style (only its hover and click here). */
public class ChatStyle {
    private HoverEvent hover;
    private ClickEvent click;
    public ChatStyle setChatHoverEvent(HoverEvent e) { hover = e; return this; }
    public HoverEvent getChatHoverEvent() { return hover; }
    public ChatStyle setChatClickEvent(ClickEvent e) { click = e; return this; }
    public ClickEvent getChatClickEvent() { return click; }
}
