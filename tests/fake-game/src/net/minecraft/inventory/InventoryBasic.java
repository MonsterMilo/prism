package net.minecraft.inventory;
public class InventoryBasic implements IInventory {
    private final String title;
    public final net.minecraft.item.ItemStack[] items;
    public InventoryBasic(String title, int size) { this.title = title; this.items = new net.minecraft.item.ItemStack[size]; }
    public net.minecraft.item.ItemStack getStackInSlot(int index) { return items[index]; }
    public net.minecraft.util.IChatComponent getDisplayName() { return new net.minecraft.util.ChatComponentText(title); }
}
