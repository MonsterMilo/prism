package net.minecraft.client.gui;
public class FontRenderer {
    public int FONT_HEIGHT = 9;
    public static int draws;
    public int drawStringWithShadow(String text, float x, float y, int color) {
        if (GuiNewChat.drawing) {   // the chat box's lines: printed on their own while the chat tests ask
            if (GuiNewChat.log) System.out.println("GAME CHATLINE " + text + " at " + (int) (x + net.minecraft.client.renderer.GlStateManager.tx));
            return text.length() * 6;
        }
        if (draws++ == 0) System.out.println("DRAW text '" + text + "' at " + (int) x + "," + (int) y);
        if (logAll) System.out.println("GAME TEXT " + text + " at " + (int) x + "," + (int) y);
        return text.length() * 6;
    }
    public int getStringWidth(String text) { return text.replaceAll("\u00a7.", "").length() * 6; }
    public int getCharWidth(char c) { return 6; }
    public boolean getUnicodeFlag() { return false; }
    private net.minecraft.util.ResourceLocation locationFontTexture = new net.minecraft.util.ResourceLocation("textures/font/ascii.png");
    /** While true, every string drawn is printed (the tab list test). */
    public static boolean logAll;
    public java.util.List<String> listFormattedStringToWidth(String text, int width) {
        return new java.util.ArrayList<>(java.util.Arrays.asList(text.split("\n")));
    }
}
