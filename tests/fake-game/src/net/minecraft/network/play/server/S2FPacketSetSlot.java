package net.minecraft.network.play.server;
public class S2FPacketSetSlot implements net.minecraft.network.Packet {
    private final int windowId, slot;
    private final net.minecraft.item.ItemStack item;
    public S2FPacketSetSlot(int windowId, int slot, net.minecraft.item.ItemStack item) { this.windowId = windowId; this.slot = slot; this.item = item; }
    public int func_149175_c() { return windowId; }
    public int func_149173_d() { return slot; }
    public net.minecraft.item.ItemStack func_149174_e() { return item; }
}
