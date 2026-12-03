package net.minecraft.network.play.server;
public class S01PacketJoinGame implements net.minecraft.network.Packet {
    /** You are entity 1, survival, overworld. */
    public void writePacketData(net.minecraft.network.PacketBuffer buf) {
        buf.writeInt(1);
        buf.writeByte(0);
        buf.writeByte(0);
        buf.writeByte(0);
        buf.writeByte(16);
        buf.writeString("default");
        buf.writeBoolean(false);
    }
}
