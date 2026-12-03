package net.minecraft.event;

import net.minecraft.util.IChatComponent;

/** Like Minecraft's: what a chat line shows when hovered. */
public class HoverEvent {
    public enum Action { SHOW_TEXT, SHOW_ACHIEVEMENT, SHOW_ITEM, SHOW_ENTITY }
    private final Action action;
    private final IChatComponent value;
    public HoverEvent(Action action, IChatComponent value) { this.action = action; this.value = value; }
    public Action getAction() { return action; }
    public IChatComponent getValue() { return value; }
}
