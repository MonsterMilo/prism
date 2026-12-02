package net.minecraft.network;

import io.netty.buffer.ByteBuf;

/** Like Minecraft's: a ByteBuf around another (Netty's SwappedByteBuf does the delegating; only bytes are read). */
public class PacketBuffer extends io.netty.buffer.SwappedByteBuf {
    public PacketBuffer(ByteBuf wrapped) { super(wrapped); }

    public PacketBuffer writeVarIntToBuffer(int v) {
        while ((v & ~0x7F) != 0) {
            writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        writeByte(v);
        return this;
    }

    public PacketBuffer writeString(String s) {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        writeVarIntToBuffer(b.length);
        writeBytes(b);
        return this;
    }
}
