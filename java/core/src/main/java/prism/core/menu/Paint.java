package prism.core.menu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import org.lwjgl.opengl.GL11;

/**
 * Drawing for the menu, straight to OpenGL in GUI coordinates. Everything happens between
 * {@link #begin()} and {@link #end()}, which save and restore the GL state, so Minecraft's own
 * state cache never goes out of sync. Shape edges get a one-pixel fade (smooth without multisampling).
 */
final class Paint {
    private Paint() {}

    /** Size of one screen pixel in GUI units (1 / GUI scale). */
    static float pixel = 0.5f;
    /** Screen pixels per GUI unit. */
    static float scale = 2f;
    /** Multiplies every alpha (open/close fade). */
    static float fade = 1f;
    private static int viewportH;

    private static final IntBuffer VIEWPORT = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asIntBuffer();

    /** Saves GL state and sets up for flat 2D drawing. {@code guiWidth}: the screen width in GUI units. */
    static void begin(int guiWidth) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        int vw = VIEWPORT.get(2);
        viewportH = VIEWPORT.get(3);
        scale = guiWidth > 0 && vw > 0 ? (float) vw / guiWidth : 2f;
        pixel = 1f / scale;
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    static void end() {
        GL11.glPopMatrix();
        GL11.glPopAttrib();
    }

    /** Only draw inside this rectangle (GUI units) until {@link #unclip()}. */
    static void clip(float x, float y, float w, float h) {
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        int px = Math.round(x * scale), py = Math.round(y * scale);
        int pw = Math.round(w * scale), ph = Math.round(h * scale);
        GL11.glScissor(px, viewportH - py - ph, Math.max(0, pw), Math.max(0, ph));
    }

    static void unclip() { GL11.glDisable(GL11.GL_SCISSOR_TEST); }

    static int alpha(int argb, float a) {
        int base = (argb >>> 24) & 255;
        return (Math.max(0, Math.min(255, Math.round(base * a))) << 24) | (argb & 0xFFFFFF);
    }

    private static void color(int argb, float extraAlpha) {
        GL11.glColor4f(((argb >> 16) & 255) / 255f, ((argb >> 8) & 255) / 255f, (argb & 255) / 255f,
                ((argb >>> 24) & 255) / 255f * fade * extraAlpha);
    }

    static void rect(float x, float y, float w, float h, int argb) {
        if (w <= 0 || h <= 0) return;
        color(argb, 1);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x, y + h);
        GL11.glVertex2f(x + w, y + h);
        GL11.glVertex2f(x + w, y);
        GL11.glEnd();
    }

    private static final int SEG = 8, N = 4 * (SEG + 1);
    private static final float[] NX = new float[N], NY = new float[N], PX = new float[N], PY = new float[N];
    private static final int[] CORNER = new int[N];

    static {
        // corners clockwise on screen (y points down): top left, top right, bottom right, bottom left
        int[] starts = {180, 270, 0, 90};
        int k = 0;
        for (int c = 0; c < 4; c++) {
            for (int i = 0; i <= SEG; i++, k++) {
                double a = Math.toRadians(starts[c] + i * 90.0 / SEG);
                NX[k] = (float) Math.cos(a);
                NY[k] = (float) Math.sin(a);
                CORNER[k] = c;
            }
        }
    }

    static void round(float x, float y, float w, float h, float r, int argb) {
        if (w <= 0 || h <= 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        float l = x + r, t = y + r, rt = x + w - r, b = y + h - r;
        for (int k = 0; k < N; k++) {
            int c = CORNER[k];
            PX[k] = (c == 0 || c == 3 ? l : rt) + NX[k] * r;
            PY[k] = (c < 2 ? t : b) + NY[k] * r;
        }
        fill(PX, PY, NX, NY, N, argb, null);
    }

    /** Rounded rect filled with a left-to-right gradient. */
    static void roundGradient(float x, float y, float w, float h, float r, int argbLeft, int argbRight) {
        if (w <= 0 || h <= 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        float l = x + r, t = y + r, rt = x + w - r, b = y + h - r;
        int[] colors = new int[N];
        for (int k = 0; k < N; k++) {
            int c = CORNER[k];
            PX[k] = (c == 0 || c == 3 ? l : rt) + NX[k] * r;
            PY[k] = (c < 2 ? t : b) + NY[k] * r;
            colors[k] = mix(argbLeft, argbRight, (PX[k] - x) / w);
        }
        fill(PX, PY, NX, NY, N, argbLeft, colors);
    }

    static void circle(float cx, float cy, float r, int argb) { round(cx - r, cy - r, r * 2, r * 2, r, argb); }

    /** The Prism gem: a diamond, pink to cyan. */
    static void gem(float cx, float cy, float size) {
        float h = size / 2;
        float[] px = {cx, cx - h, cx, cx + h}, py = {cy - h, cy, cy + h, cy};
        float[] nx = {0, -1, 0, 1}, ny = {-1, 0, 1, 0};
        int[] colors = {0xFF9B6BFF, 0xFFFF7AD9, 0xFF9B6BFF, 0xFF4FD1FF};
        fill(px, py, nx, ny, 4, 0xFFFFFFFF, colors);
    }

    /** A convex outline (points with outward normals): filled, plus a one-pixel fading ring outside. */
    private static void fill(float[] px, float[] py, float[] nx, float[] ny, int n, int argb, int[] colors) {
        float f = pixel / 2;
        GL11.glBegin(GL11.GL_POLYGON);
        for (int i = 0; i < n; i++) {
            color(colors == null ? argb : colors[i], 1);
            GL11.glVertex2f(px[i] - nx[i] * f, py[i] - ny[i] * f);
        }
        GL11.glEnd();
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int j = 0; j <= n; j++) {
            int i = j % n;
            int c = colors == null ? argb : colors[i];
            color(c, 1);
            GL11.glVertex2f(px[i] - nx[i] * f, py[i] - ny[i] * f);
            color(c, 0);
            GL11.glVertex2f(px[i] + nx[i] * f, py[i] + ny[i] * f);
        }
        GL11.glEnd();
    }

    /** Horizontal gradient strip (no rounding). */
    static void hGradient(float x, float y, float w, float h, int... argbs) {
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < argbs.length - 1; i++) {
            float x0 = x + w * i / (argbs.length - 1), x1 = x + w * (i + 1) / (argbs.length - 1);
            color(argbs[i], 1);
            GL11.glVertex2f(x0, y);
            GL11.glVertex2f(x0, y + h);
            color(argbs[i + 1], 1);
            GL11.glVertex2f(x1, y + h);
            GL11.glVertex2f(x1, y);
        }
        GL11.glEnd();
    }

    static int mix(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        int r = 0;
        for (int shift = 0; shift <= 24; shift += 8) {
            int ca = (a >>> shift) & 255, cb = (b >>> shift) & 255;
            r |= Math.round(ca + (cb - ca) * t) << shift;
        }
        return r;
    }

    static float ease(float t) {
        t = Math.max(0, Math.min(1, t));
        return 1 - (1 - t) * (1 - t) * (1 - t);
    }
}
