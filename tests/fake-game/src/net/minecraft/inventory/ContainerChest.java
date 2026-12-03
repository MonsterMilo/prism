package net.minecraft.inventory;
/** A chest menu: its rows of 9, then your inventory (36 slots) below. */
public class ContainerChest extends Container {
    public ContainerChest(IInventory chest, int rows, IInventory player) {
        for (int r = 0; r < rows; r++) for (int c = 0; c < 9; c++) addSlotToContainer(new Slot(chest, c + r * 9, 8 + c * 18, 18 + r * 18));
        for (int i = 0; i < 36; i++) addSlotToContainer(new Slot(player, i, 8 + i % 9 * 18, 30 + rows * 18 + i / 9 * 18));
    }
}
