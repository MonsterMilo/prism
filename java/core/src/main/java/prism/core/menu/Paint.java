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
    private static int viewportW, viewportH;

    private static final IntBuffer VIEWPORT = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asIntBuffer();

    private static long warmCheckedAt;

    /** Every frame (client thread): gets the menu's text ready ahead at the screen's scale; looks once a second. */
    static void warmText(int guiWidth) {
        long now = System.nanoTime();
        if (guiWidth <= 0 || (warmCheckedAt != 0 && now - warmCheckedAt < 1_000_000_000L)) return;
        warmCheckedAt = now;
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        int vw = VIEWPORT.get(2);
        if (vw > 0) Text.warm((float) vw / guiWidth);
    }

    /** Saves GL state and sets up for flat 2D drawing. {@code guiWidth}: the screen width in GUI units. */
    static void begin(int guiWidth) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        int vw = VIEWPORT.get(2);
        viewportW = vw;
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

    /** Points per corner: enough that a big corner at a high GUI scale stays a curve, not facets. */
    private static final int SEG = 24, N = 4 * (SEG + 1);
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
        round(x, y, w, h, r, r, r, r, argb);
    }

    /** Rounded rect with its own radius per corner: top left, top right, bottom right, bottom left. */
    static void round(float x, float y, float w, float h, float tl, float tr, float br, float bl, int argb) {
        if (w <= 0 || h <= 0) return;
        float f = pixel / 2;
        contour(x, y, w, h, tl, tr, br, bl, -f, PX, PY);
        contour(x, y, w, h, tl, tr, br, bl, f, QX, QY);
        fill(PX, PY, QX, QY, N, argb, null);
    }

    /**
     * Points around a rounded rect grown by {@code out} on every side (negative: shrunk). The corners
     * keep their centres, so the outline stays convex even where a radius is 0.
     * Radii are clamped to half the shorter side first.
     */
    private static void contour(float x, float y, float w, float h, float tl, float tr, float br, float bl,
                                float out, float[] px, float[] py) {
        float max = Math.min(w, h) / 2;
        float[] rs = {Math.max(0, Math.min(tl, max)), Math.max(0, Math.min(tr, max)),
                Math.max(0, Math.min(br, max)), Math.max(0, Math.min(bl, max))};
        for (int k = 0; k < N; k++) {
            int c = CORNER[k];
            float r = rs[c];
            float rr = Math.max(0, r + out);   // the grown radius
            float in = rr - out - r;            // > 0 only when a small corner shrinks past its centre
            float cx = c == 0 || c == 3 ? x + r + in : x + w - r - in;
            float cy = c < 2 ? y + r + in : y + h - r - in;
            px[k] = cx + NX[k] * rr;
            py[k] = cy + NY[k] * rr;
        }
    }

    private static final float[] QX = new float[N], QY = new float[N];

    /**
     * A border of thickness {@code t} just inside a rounded rect's edge, with soft edges on both sides.
     * A border thinner than a pixel is drawn one pixel wide and fainter, so it never breaks up.
     */
    static void ring(float x, float y, float w, float h, float r, float t, int argb) {
        if (w <= 0 || h <= 0 || argb == 0 || t <= 0) return;
        float f = pixel / 2, te = Math.max(t, pixel), mid = -t / 2;
        float k = t / te;
        contour(x, y, w, h, r, r, r, r, mid + te / 2 + f, OX, OY);   // outside: clear
        contour(x, y, w, h, r, r, r, r, mid + te / 2 - f, PX, PY);   // solid from here
        contour(x, y, w, h, r, r, r, r, mid - te / 2 + f, QX, QY);   // to here
        contour(x, y, w, h, r, r, r, r, mid - te / 2 - f, IX, IY);   // inside: clear
        strip(OX, OY, 0, PX, PY, k, argb);
        strip(PX, PY, k, QX, QY, k, argb);
        strip(QX, QY, k, IX, IY, 0, argb);
    }

    /** A band between two outlines (point for point), each with its own alpha. */
    private static void strip(float[] ax, float[] ay, float aAlpha, float[] bx, float[] by, float bAlpha, int argb) {
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int j = 0; j <= N; j++) {
            int i = j % N;
            color(argb, aAlpha);
            GL11.glVertex2f(ax[i], ay[i]);
            color(argb, bAlpha);
            GL11.glVertex2f(bx[i], by[i]);
        }
        GL11.glEnd();
    }

    /** A soft glow around a rounded rect, fading out over {@code spread}; nothing is drawn inside. */
    static void shadow(float x, float y, float w, float h, float r, float spread, int argb) {
        shadow(x, y, w, h, r, spread, 0, argb);
    }

    /** A soft shadow cast {@code dy} downwards (less than {@code spread}); nothing is drawn inside the rect. */
    static void shadow(float x, float y, float w, float h, float r, float spread, float dy, int argb) {
        if (w <= 0 || h <= 0 || argb == 0) return;
        contour(x, y, w, h, r, r, r, r, 0, PX, PY);
        contour(x, y + dy, w, h, r, r, r, r, spread, QX, QY);
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int j = 0; j <= N; j++) {
            int i = j % N;
            color(argb, 1);
            GL11.glVertex2f(PX[i], PY[i]);
            color(argb, 0);
            GL11.glVertex2f(QX[i], QY[i]);
        }
        GL11.glEnd();
    }

    // ------------------------------------------------------------------ frosted glass

    private static int blurTexture = -1;
    private static boolean blurBroken;

    /**
     * Fills a rounded rect with a blurred copy of what's behind it (the game). The screen is copied into
     * a mipmapped texture, which is drawn from a smaller mip level at nine offsets and averaged.
     * Does nothing if the graphics driver can't (the theme's colours still look right without it).
     */
    static void blurBehind(float x, float y, float w, float h, float r) {
        if (blurBroken || viewportW <= 0 || viewportH <= 0 || w <= 0 || h <= 0) return;
        try {
            if (blurTexture < 0) blurTexture = GL11.glGenTextures();
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, blurTexture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL_GENERATE_MIPMAP, GL11.GL_TRUE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            GL11.glCopyTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB, 0, 0, viewportW, viewportH, 0);
            // blur about 1/45 of the screen height: read from a copy that much smaller, at offsets around it
            float radius = Math.max(4, viewportH / 45f);
            float bias = (float) (Math.log(radius) / Math.log(2));
            GL11.glTexEnvf(GL_TEXTURE_FILTER_CONTROL, GL_TEXTURE_LOD_BIAS, bias);
            contour(x, y, w, h, r, r, r, r, pixel / 2, PX, PY);   // under the soft edge too
            float step = radius * 0.6f / viewportW, stepV = radius * 0.6f / viewportH;
            int tap = 0;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    // the running average: tap n is drawn at 1/(n+1)
                    GL11.glColor4f(1, 1, 1, fade / (tap + 1));
                    GL11.glBegin(GL11.GL_POLYGON);
                    for (int i = 0; i < N; i++) {
                        GL11.glTexCoord2f(PX[i] * scale / viewportW + dx * step, 1 - PY[i] * scale / viewportH + dy * stepV);
                        GL11.glVertex2f(PX[i], PY[i]);
                    }
                    GL11.glEnd();
                    tap++;
                }
            }
            GL11.glTexEnvf(GL_TEXTURE_FILTER_CONTROL, GL_TEXTURE_LOD_BIAS, 0);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
        } catch (Throwable t) {
            blurBroken = true;
            GL11.glDisable(GL11.GL_TEXTURE_2D);
        }
    }

    /** Frees the blur texture (client thread, when Prism unloads). */
    static void dispose() {
        if (blurTexture >= 0) GL11.glDeleteTextures(blurTexture);
        blurTexture = -1;
    }

    // GL 1.2-1.4 values (not in GL11)
    private static final int GL_GENERATE_MIPMAP = 0x8191, GL_CLAMP_TO_EDGE = 0x812F;
    private static final int GL_TEXTURE_FILTER_CONTROL = 0x8500, GL_TEXTURE_LOD_BIAS = 0x8501;

    /** Rounded rect filled with a left-to-right gradient. */
    static void roundGradient(float x, float y, float w, float h, float r, int argbLeft, int argbRight) {
        if (w <= 0 || h <= 0) return;
        float f = pixel / 2;
        contour(x, y, w, h, r, r, r, r, -f, PX, PY);
        contour(x, y, w, h, r, r, r, r, f, QX, QY);
        int[] colors = new int[N];
        for (int k = 0; k < N; k++) colors[k] = mix(argbLeft, argbRight, (PX[k] - x) / w);
        fill(PX, PY, QX, QY, N, argbLeft, colors);
    }

    static void circle(float cx, float cy, float r, int argb) { round(cx - r, cy - r, r * 2, r * 2, r, argb); }

    /** The logo gem: a diamond; colours for its top, left, bottom and right points. */
    static void gem(float cx, float cy, float size, int[] colors) {
        float h = size / 2;
        float[] px = {cx, cx - h, cx, cx + h}, py = {cy - h, cy, cy + h, cy};
        float[] nx = {0, -1, 0, 1}, ny = {-1, 0, 1, 0};
        fillNormals(px, py, nx, ny, 4, 0xFFFFFFFF, colors);
    }

    private static final float[] IX = new float[N], IY = new float[N], OX = new float[N], OY = new float[N];

    /** A convex outline (points with outward normals): filled, with a one-pixel soft edge. */
    private static void fillNormals(float[] px, float[] py, float[] nx, float[] ny, int n, int argb, int[] colors) {
        float f = pixel / 2;
        for (int i = 0; i < n; i++) {
            IX[i] = px[i] - nx[i] * f;
            IY[i] = py[i] - ny[i] * f;
            OX[i] = px[i] + nx[i] * f;
            OY[i] = py[i] + ny[i] * f;
        }
        fill(IX, IY, OX, OY, n, argb, colors);
    }

    /** Fills the inner outline and fades out to the outer one (both convex, point for point). */
    private static void fill(float[] ix, float[] iy, float[] ox, float[] oy, int n, int argb, int[] colors) {
        GL11.glBegin(GL11.GL_POLYGON);
        for (int i = 0; i < n; i++) {
            color(colors == null ? argb : colors[i], 1);
            GL11.glVertex2f(ix[i], iy[i]);
        }
        GL11.glEnd();
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int j = 0; j <= n; j++) {
            int i = j % n;
            int c = colors == null ? argb : colors[i];
            color(c, 1);
            GL11.glVertex2f(ix[i], iy[i]);
            color(c, 0);
            GL11.glVertex2f(ox[i], oy[i]);
        }
        GL11.glEnd();
    }

    /** A polyline: a quad per segment, a dot at each joint so turns stay round. */
    static void line(float[] xs, float[] ys, int n, float t, int argb) {
        if (n < 1) return;
        float h = t / 2;
        color(argb, 1);
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i + 1 < n; i++) {
            float dx = xs[i + 1] - xs[i], dy = ys[i + 1] - ys[i], len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len == 0) continue;
            float nx = -dy / len * h, ny = dx / len * h;
            GL11.glVertex2f(xs[i] + nx, ys[i] + ny);
            GL11.glVertex2f(xs[i] - nx, ys[i] - ny);
            GL11.glVertex2f(xs[i + 1] - nx, ys[i + 1] - ny);
            GL11.glVertex2f(xs[i + 1] + nx, ys[i + 1] + ny);
        }
        GL11.glEnd();
        for (int i = 0; i < n; i++) dot(xs[i], ys[i], h, argb);
    }

    /** A small filled circle (a fan of 12). */
    static void dot(float cx, float cy, float r, int argb) {
        color(argb, 1);
        GL11.glBegin(GL11.GL_TRIANGLE_FAN);
        GL11.glVertex2f(cx, cy);
        for (int i = 0; i <= 12; i++) {
            double a = i * Math.PI / 6;
            GL11.glVertex2f(cx + (float) Math.cos(a) * r, cy + (float) Math.sin(a) * r);
        }
        GL11.glEnd();
    }

    /** From a polyline down to {@code bottom}, a vertical fade from {@code top} to {@code under}. */
    static void area(float[] xs, float[] ys, int n, float bottom, int top, int under) {
        if (n < 2) return;
        float minY = bottom;
        for (int i = 0; i < n; i++) minY = Math.min(minY, ys[i]);
        float span = Math.max(1e-3f, bottom - minY);
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int i = 0; i < n; i++) {
            int c = mix(top, under, (ys[i] - minY) / span);
            color(c, 1);
            GL11.glVertex2f(xs[i], ys[i]);
            color(under, 1);
            GL11.glVertex2f(xs[i], bottom);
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
