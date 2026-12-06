package net.minecraft.network.play.server;
public class S30PacketWindowItems implements net.minecraft.network.Packet {
    private final int windowId;
    private final net.minecraft.item.ItemStack[] items;
    public S30PacketWindowItems(int windowId, net.minecraft.item.ItemStack[] items) { this.windowId = windowId; this.items = items; }
    public int func_148911_c() { return windowId; }
    public net.minecraft.item.ItemStack[] getItemStacks() { return items; }
}
