package net.minecraft.client.entity;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.play.client.C01PacketChatMessage;
public class EntityPlayerSP {
    private final NetHandlerPlayClient sendQueue;
    public EntityPlayerSP(NetHandlerPlayClient sendQueue) { this.sendQueue = sendQueue; }
    public void sendChatMessage(String message) { sendQueue.getNetworkManager().sendPacket(new C01PacketChatMessage(message)); }
}
