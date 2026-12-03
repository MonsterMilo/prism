package net.minecraft.inventory;
public class Container {
    public java.util.List<Slot> inventorySlots = new java.util.ArrayList<>();
    protected Slot addSlotToContainer(Slot s) { s.slotNumber = inventorySlots.size(); inventorySlots.add(s); return s; }
}
