package net.minecraft.item;
public class ItemStack {
    public int stackSize;
    private final Item item; private final int meta;
    private net.minecraft.nbt.NBTTagCompound tag;
    public ItemStack(Item item, int count, int meta) { this.item = item; this.stackSize = count; this.meta = meta; }
    public ItemStack withTag(net.minecraft.nbt.NBTTagCompound tag) { this.tag = tag; return this; }
    public Item getItem() { return item; }
    public int getMetadata() { return meta; }
    public String getDisplayName() {
        if (tag != null && tag.getCompoundTag("display").values.containsKey("Name")) return (String) tag.getCompoundTag("display").values.get("Name");
        return item.id.replace('_', ' ');
    }
    public boolean isItemEnchanted() { return tag != null && tag.values.containsKey("ench"); }
    public net.minecraft.nbt.NBTTagCompound getTagCompound() { return tag; }
}
