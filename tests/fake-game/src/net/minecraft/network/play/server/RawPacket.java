package net.minecraft.network.play.server;

/**
 * Not Minecraft's: a server packet that is just its wire bytes (the test writes them), named like
 * the real one by a subclass, for the anticheat's packet reader. Writes itself like the real ones.
 */
public abstract class RawPacket implements net.minecraft.network.Packet {
    private final byte[] data;
    protected RawPacket(byte[] data) { this.data = data; }
    public void readPacketData(net.minecraft.network.PacketBuffer buf) { throw new UnsupportedOperationException(); }
    public void writePacketData(net.minecraft.network.PacketBuffer buf) { buf.writeBytes(data); }
}
