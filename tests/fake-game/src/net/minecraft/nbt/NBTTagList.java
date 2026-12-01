package net.minecraft.nbt;
public class NBTTagList {
    public final java.util.List<String> strings = new java.util.ArrayList<>();
    public NBTTagList add(String s) { strings.add(s); return this; }
    public int tagCount() { return strings.size(); }
    public String getStringTagAt(int i) { return strings.get(i); }
}
