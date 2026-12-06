package net.minecraft.network.play.client;
public class C0DPacketCloseWindow implements net.minecraft.network.Packet {
    public final int windowId;
    public C0DPacketCloseWindow(int windowId) { this.windowId = windowId; }
    @Override public String toString() { return String.valueOf(windowId); }
}
