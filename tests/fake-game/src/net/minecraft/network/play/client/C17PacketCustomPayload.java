package net.minecraft.network.play.client;

import net.minecraft.network.PacketBuffer;

/** A plugin channel message to the server. */
public class C17PacketCustomPayload implements net.minecraft.network.Packet {
    private String channel;
    private PacketBuffer data;

    public C17PacketCustomPayload(String channel, PacketBuffer data) {
        this.channel = channel;
        this.data = data;
    }

    public String getChannelName() { return channel; }
}
