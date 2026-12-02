package net.minecraft.network.play.server;

import net.minecraft.util.IChatComponent;

/** A title or subtitle in the middle of the screen ("VICTORY!"). */
public class S45PacketTitle implements net.minecraft.network.Packet {
    public enum Type { TITLE, SUBTITLE, TIMES, CLEAR, RESET }

    private Type type;
    private IChatComponent message;

    public S45PacketTitle(Type type, IChatComponent message) {
        this.type = type;
        this.message = message;
    }

    public Type getType() { return type; }
    public IChatComponent getMessage() { return message; }
}
