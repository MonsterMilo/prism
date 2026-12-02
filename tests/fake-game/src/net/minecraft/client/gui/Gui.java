package net.minecraft.client.gui;
public class Gui {
    public static int rects;
    public static void drawRect(int l, int t, int r, int b, int color) { rects++; }
    public static void drawScaledCustomSizeModalRect(int x, int y, float u, float v, int uw, int vh, int w, int h, float tw, float th) {}
}
