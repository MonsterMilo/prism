package net.minecraft.client.gui.inventory;
/** Like 1.8.9: the slots are drawn, then the foreground layer (labels) inside the menu's coordinates, then the tooltip. */
public class GuiContainer extends net.minecraft.client.gui.GuiScreen {
    public net.minecraft.inventory.Container inventorySlots;
    public GuiContainer(net.minecraft.inventory.Container c) { inventorySlots = c; }
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        net.minecraft.client.gui.FontRenderer.logAll = true;
        System.out.println("GAME MENU slots drawn");
        drawGuiContainerForegroundLayer(mouseX, mouseY);
        System.out.println("GAME MENU tooltip");
        net.minecraft.client.gui.FontRenderer.logAll = false;
    }
    protected void drawGuiContainerForegroundLayer(int mouseX, int mouseY) {}
    protected void handleMouseClick(net.minecraft.inventory.Slot slot, int slotId, int clickedButton, int clickType) {
        System.out.println("GAME CLICK " + slotId + " button " + clickedButton + " mode " + clickType);
    }
    /** Test helper: a click on a slot, as mouseClicked would make it. */
    public void testSlotClick(int slotId, int button, int mode) {
        handleMouseClick(inventorySlots.inventorySlots.get(slotId), slotId, button, mode);
    }
}
