package net.minecraft.inventory;
public interface IInventory extends net.minecraft.world.IWorldNameable {
    net.minecraft.item.ItemStack getStackInSlot(int index);
}
