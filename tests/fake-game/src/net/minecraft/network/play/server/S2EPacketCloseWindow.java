package net.minecraft.network.play.server;
public class S2EPacketCloseWindow implements net.minecraft.network.Packet {
    private int windowId;
    public S2EPacketCloseWindow(int windowId) { this.windowId = windowId; }
}
