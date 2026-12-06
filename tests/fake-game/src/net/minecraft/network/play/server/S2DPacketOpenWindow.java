package net.minecraft.network.play.server;
public class S2DPacketOpenWindow implements net.minecraft.network.Packet {
    private final int windowId, slotCount;
    private final String guiId;
    private final net.minecraft.util.IChatComponent title;
    public S2DPacketOpenWindow(int windowId, String guiId, net.minecraft.util.IChatComponent title, int slotCount) {
        this.windowId = windowId; this.guiId = guiId; this.title = title; this.slotCount = slotCount;
    }
    public int getWindowId() { return windowId; }
    public String getGuiId() { return guiId; }
    public net.minecraft.util.IChatComponent getWindowTitle() { return title; }
    public int getSlotCount() { return slotCount; }
}
