package net.minecraft.client.gui;
public class Gui {
    public static int rects;
    public static void drawRect(int l, int t, int r, int b, int color) {
        rects++;
        // in the tab list, shades other than the game's own (rows and box) are logged
        if (FontRenderer.logAll && color != 553648127 && color != Integer.MIN_VALUE)
            System.out.println("GAME RECT " + Integer.toHexString(color) + " at " + l + "," + t);
    }
    public static void drawScaledCustomSizeModalRect(int x, int y, float u, float v, int uw, int vh, int w, int h, float tw, float th) {}
}
