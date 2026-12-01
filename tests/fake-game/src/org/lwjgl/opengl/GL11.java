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
    public static void glBegin(int mode) { draws++; }
    public static void glEnd() {}
    public static void glVertex2f(float x, float y) {}
    public static void glTexCoord2f(float s, float t) {}
    public static void glColor4f(float r, float g, float b, float a) {}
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
