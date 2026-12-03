package net.minecraft.inventory;
public class Slot {
    public final IInventory inventory;
    private final int index;
    public int slotNumber, xDisplayPosition, yDisplayPosition;
    public Slot(IInventory inventory, int index, int x, int y) { this.inventory = inventory; this.index = index; xDisplayPosition = x; yDisplayPosition = y; }
    public net.minecraft.item.ItemStack getStack() { return inventory.getStackInSlot(index); }
}
