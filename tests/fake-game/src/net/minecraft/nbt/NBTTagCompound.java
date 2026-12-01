package net.minecraft.nbt;
public class NBTTagCompound {
    public final java.util.Map<String, Object> values = new java.util.HashMap<>();
    public NBTTagCompound set(String k, Object v) { values.put(k, v); return this; }
    public NBTTagCompound getCompoundTag(String k) { Object v = values.get(k); return v instanceof NBTTagCompound ? (NBTTagCompound) v : new NBTTagCompound(); }
    public NBTTagList getTagList(String k, int type) { Object v = values.get(k); return v instanceof NBTTagList ? (NBTTagList) v : new NBTTagList(); }
}
