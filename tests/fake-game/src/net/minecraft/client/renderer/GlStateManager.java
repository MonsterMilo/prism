package net.minecraft.client.renderer;

public class GlStateManager {
    /** The x translation in effect (only translate's x is tracked; tests read where things land). */
    public static float tx;
    /** The y translation in effect (name tag lines are placed with it). */
    public static float ty;
    private static final java.util.ArrayDeque<float[]> stack = new java.util.ArrayDeque<>();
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
    public static void pushMatrix() { stack.push(new float[] {tx, ty}); }
    public static void popMatrix() {
        float[] t = stack.isEmpty() ? new float[2] : stack.pop();
        tx = t[0];
        ty = t[1];
    }
    public static void translate(float x, float y, float z) { tx += x; ty += y; }
    public static void rotate(float angle, float x, float y, float z) {}
    public static void disableLighting() {}
    public static void enableLighting() {}
    public static void depthMask(boolean on) {}
    public static void disableBlend() {}
    public static void scale(float x, float y, float z) {}
}
