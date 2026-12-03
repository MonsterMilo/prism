package net.minecraft.util;

import net.minecraft.event.HoverEvent;

/** Like Minecraft's: a chat line's style (only its hover here). */
public class ChatStyle {
    private HoverEvent hover;
    public ChatStyle setChatHoverEvent(HoverEvent e) { hover = e; return this; }
    public HoverEvent getChatHoverEvent() { return hover; }
}
