package net.minecraft.network.play.server;

import net.minecraft.network.PacketBuffer;

/** A plugin channel message from the server (the Hypixel Mod API uses these). */
public class S3FPacketCustomPayload implements net.minecraft.network.Packet {
    private String channel;
    private PacketBuffer data;

    public S3FPacketCustomPayload(String channel, PacketBuffer data) {
        this.channel = channel;
        this.data = data;
    }

    public String getChannelName() { return channel; }
    public PacketBuffer getBufferData() { return data; }
}
