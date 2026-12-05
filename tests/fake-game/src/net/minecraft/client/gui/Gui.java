package net.minecraft.client.gui;
public class Gui {
    public static int rects;
    public static void drawRect(int l, int t, int r, int b, int color) {
        if (GuiNewChat.drawing) {   // a chat line's own background starts at 0; anything further right is Prism's
            if (GuiNewChat.log && l > 0) System.out.println("GAME FACEBG at " + l + "," + t + " to " + r);
            return;
        }
        rects++;
        // in the tab list, shades other than the game's own (rows and box) are logged
        if (color == 0x40000000) return;   // a name label's background, in the world
        if (FontRenderer.logAll && color != 553648127 && color != Integer.MIN_VALUE)
            System.out.println("GAME RECT " + Integer.toHexString(color) + " at " + l + "," + t);
    }
    public static void drawScaledCustomSizeModalRect(int x, int y, float u, float v, int uw, int vh, int w, int h, float tw, float th) {
        if (GuiNewChat.log && u == 8f && v == 8f) System.out.println("GAME FACE at " + (int) (x + net.minecraft.client.renderer.GlStateManager.tx) + "," + y);
    }
    /** While true, where the hotbar's selection box lands is printed (the hotbar test). */
    public static boolean logHotbar;
    public void drawTexturedModalRect(int x, int y, int u, int v, int w, int h) {
        if (logHotbar && v == 22) System.out.println("GAME HOTBAR at " + Math.round(x + net.minecraft.client.renderer.GlStateManager.tx));
    }
}
