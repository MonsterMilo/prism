package net.minecraft.client.entity;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.play.client.C01PacketChatMessage;
public class EntityPlayerSP extends net.minecraft.entity.player.EntityPlayer {
    public final NetHandlerPlayClient sendQueue;
    public EntityPlayerSP(NetHandlerPlayClient sendQueue) {
        super(new com.mojang.authlib.GameProfile(java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), "Tester"));
        this.sendQueue = sendQueue;
    }
    public void sendChatMessage(String message) { sendQueue.getNetworkManager().sendPacket(new C01PacketChatMessage(message)); }
}
