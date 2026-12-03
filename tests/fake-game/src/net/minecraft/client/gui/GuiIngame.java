package net.minecraft.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;

public class GuiIngame extends Gui {
    private final GuiNewChat chat = new GuiNewChat();
    private int updateCounter;
    public GuiNewChat getChatGUI() { return chat; }
    public int getUpdateCounter() { return updateCounter; }
    public void updateTick() { updateCounter++; }

    public void renderGameOverlay(float partialTicks) {
        if (partialTicks < 0) return;   // a second return, to check TAIL hooks every exit
        drawHud(partialTicks);
    }

    /** The hotbar and the chat box, as both HUDs (vanilla and Forge's) draw them. */
    protected void drawHud(float partialTicks) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null) renderTooltip(new ScaledResolution(mc), partialTicks);
        GlStateManager.pushMatrix();
        GlStateManager.translate(0.0F, 240 - 48, 0.0F);
        chat.drawChat(updateCounter);
        GlStateManager.popMatrix();
    }

    /** Like 1.8.9: the hotbar, then the selection box over the held slot, then the items. */
    protected void renderTooltip(ScaledResolution sr, float partialTicks) {
        Minecraft mc = Minecraft.getMinecraft();
        int i = sr.getScaledWidth() / 2;
        drawTexturedModalRect(i - 91, sr.getScaledHeight() - 22, 0, 0, 182, 22);
        drawTexturedModalRect(i - 91 - 1 + mc.thePlayer.inventory.currentItem * 20, sr.getScaledHeight() - 22 - 1, 0, 22, 24, 22);
        GlStateManager.enableRescaleNormal();
    }
}
