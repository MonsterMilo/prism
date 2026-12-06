package net.minecraft.network.play.client;
public class C0FPacketConfirmTransaction implements net.minecraft.network.Packet {
    public final int windowId;
    public final short action;
    public final boolean accepted;
    public C0FPacketConfirmTransaction(int windowId, short action, boolean accepted) { this.windowId = windowId; this.action = action; this.accepted = accepted; }
    @Override public String toString() { return windowId + " " + action + " " + accepted; }
}
