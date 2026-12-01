package net.minecraft.entity.player;
public class InventoryPlayer {
    public net.minecraft.item.ItemStack[] mainInventory = new net.minecraft.item.ItemStack[36];
    public net.minecraft.item.ItemStack[] armorInventory = new net.minecraft.item.ItemStack[4];   // boots first
    public int currentItem;
}
