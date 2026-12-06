package net.minecraft.network.play.client;
public class C0EPacketClickWindow implements net.minecraft.network.Packet {
    public final int windowId, slot, button, mode;
    public final net.minecraft.item.ItemStack item;
    public final short action;
    public C0EPacketClickWindow(int windowId, int slot, int button, int mode, net.minecraft.item.ItemStack item, short action) {
        this.windowId = windowId; this.slot = slot; this.button = button; this.mode = mode; this.item = item; this.action = action;
    }
    @Override public String toString() { return windowId + " " + slot + " " + button + " " + mode + " " + (item == null ? "-" : item.getDisplayName()) + " " + action; }
}
