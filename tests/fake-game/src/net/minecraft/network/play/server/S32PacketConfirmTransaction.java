package net.minecraft.network.play.server;
public class S32PacketConfirmTransaction implements net.minecraft.network.Packet {
    private final int windowId;
    private final short action;
    private final boolean accepted;
    public S32PacketConfirmTransaction(int windowId, short action, boolean accepted) { this.windowId = windowId; this.action = action; this.accepted = accepted; }
    public int getWindowId() { return windowId; }
    public short getActionNumber() { return action; }
    public boolean func_148888_e() { return accepted; }
}
