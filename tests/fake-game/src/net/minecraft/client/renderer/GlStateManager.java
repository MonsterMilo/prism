package net.minecraft.client.renderer;

public class GlStateManager {
    /** The x translation in effect (only translate's x is tracked; tests read where things land). */
    public static float tx;
    private static final java.util.ArrayDeque<Float> stack = new java.util.ArrayDeque<>();
    public static void color(float r, float g, float b, float a) {}
    public static void color(float r, float g, float b) {}
    public static void enableAlpha() {}
    public static void disableDepth() {}
    public static void enableDepth() {}
    public static void enableBlend() {}
    public static void enableTexture2D() {}
    public static void disableTexture2D() {}
    public static void bindTexture(int texture) { if (texture == 0) System.out.println("GAME TEXTURE unbound"); }
    public static void enableRescaleNormal() {}
    public static void tryBlendFuncSeparate(int a, int b, int c, int d) {}
    public static void pushMatrix() { stack.push(tx); }
    public static void popMatrix() { tx = stack.isEmpty() ? 0 : stack.pop(); }
    public static void translate(float x, float y, float z) { tx += x; }
    public static void scale(float x, float y, float z) {}
}
