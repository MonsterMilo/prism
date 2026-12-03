package net.minecraft.client.gui.inventory;
public class GuiChest extends GuiContainer {
    private final net.minecraft.inventory.IInventory upperChestInventory, lowerChestInventory;
    public GuiChest(net.minecraft.inventory.IInventory upper, net.minecraft.inventory.IInventory lower, int rows) {
        super(new net.minecraft.inventory.ContainerChest(lower, rows, upper));
        upperChestInventory = upper;
        lowerChestInventory = lower;
    }
    protected void drawGuiContainerForegroundLayer(int mouseX, int mouseY) {
        System.out.println("GAME MENU labels " + lowerChestInventory.getDisplayName().getUnformattedText());
    }
}
