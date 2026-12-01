package net.minecraft.entity.item;
public class EntityItem extends net.minecraft.entity.Entity {
    private final net.minecraft.item.ItemStack stack;
    public EntityItem(net.minecraft.item.ItemStack stack) { this.stack = stack; }
    public net.minecraft.item.ItemStack getEntityItem() { return stack; }
}
