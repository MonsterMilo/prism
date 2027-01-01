package org.lwjgl.opengl;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/** No-op stand-in for the GL calls Prism's menu makes; reports an 854x480 window. */
public final class GL11 {
    private GL11() {}
    public static int draws;
    public static void glGetInteger(int pname, IntBuffer params) {
        params.put(0, 0).put(1, 0).put(2, 854).put(3, 480);
    }
    public static void glBegin(int mode) { draws++; vertices = new StringBuilder(); }
    public static void glEnd() {   // the chat tests read the [Prism] tag's gradient: each corner's x and colour
        if (net.minecraft.client.gui.GuiNewChat.log && net.minecraft.client.gui.GuiNewChat.drawing && vertices.length() > 0) {
            System.out.println("GAME GLYPHS at " + (int) net.minecraft.client.renderer.GlStateManager.tx + vertices);
        }
        if (net.minecraft.client.gui.FontRenderer.logAll && corner != null) System.out.println("GAME ICON " + color + " at " + corner);   // the tab list
        corner = null;
        vertices = new StringBuilder();
    }
    private static String corner;
    private static StringBuilder vertices = new StringBuilder();
    private static String color = "";
    public static void glVertex2f(float x, float y) { if (corner == null) corner = (int) x + "," + (int) y; }
    public static void glVertex3f(float x, float y, float z) { vertices.append(' ').append(Math.round(x * 100) / 100f).append('=').append(color); }
    public static void glTexCoord2f(float s, float t) {}
    public static void glColor4f(float r, float g, float b, float a) {
        color = String.format("%02x%02x%02x", Math.round(r * 255), Math.round(g * 255), Math.round(b * 255));
    }
    public static void glEnable(int cap) {}
    public static void glDisable(int cap) {}
    public static void glBlendFunc(int s, int d) {}
    public static void glShadeModel(int mode) {}
    public static void glPushAttrib(int mask) {}
    public static void glPopAttrib() {}
    public static void glPushClientAttrib(int mask) {}
    public static void glPopClientAttrib() {}
    public static void glPushMatrix() {}
    public static void glPopMatrix() {}
    public static void glScissor(int x, int y, int w, int h) {}
    private static int textures;
    public static int glGenTextures() { return ++textures; }
    public static void glBindTexture(int target, int texture) {}
    public static void glDeleteTextures(int texture) { System.out.println("GL delete texture " + texture); }
    public static void glPixelStorei(int pname, int param) {}
    public static void glTexParameteri(int target, int pname, int param) {}
    public static void glCopyTexImage2D(int target, int level, int internalformat, int x, int y, int width, int height, int border) {}
    public static void glTexEnvf(int target, int pname, float param) {}
    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border,
                                    int format, int type, ByteBuffer pixels) {}
}
