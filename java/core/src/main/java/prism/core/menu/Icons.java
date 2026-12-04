package prism.core.menu;

/** Small line icons for the menu's sidebar, about 10 px across, drawn with {@link Paint}. */
final class Icons {
    private Icons() {}

    private static final float T = 1.1f;

    /** The icon for a page, centred on (cx, cy). */
    static void draw(String page, float cx, float cy, int c) {
        switch (page) {
            case "prism": gear(cx, cy, c); break;
            case MenuModel.SOURCES: key(cx, cy, c); break;
            case MenuModel.CATALOG: plus(cx, cy, c); break;
            case "stats": bars(cx, cy, c); break;
            case "nicks": person(cx, cy, c); break;
            case "tags": tag(cx, cy, c); break;
            case "lobby": hourglass(cx, cy, c); break;
            case "anticheat": shield(cx, cy, c); break;
            case "helpers": clock(cx, cy, c); break;
            case "visuals": eye(cx, cy, c); break;
            default: block(cx, cy, c); break;
        }
    }

    private static void ring(float cx, float cy, float r, int c) {
        int n = 20;
        float[] xs = new float[n + 1], ys = new float[n + 1];
        for (int i = 0; i <= n; i++) {
            double a = Math.PI * 2 * i / n;
            xs[i] = cx + (float) Math.cos(a) * r;
            ys[i] = cy + (float) Math.sin(a) * r;
        }
        Paint.line(xs, ys, n + 1, T, c);
    }

    /** A path of points relative to the centre: x0, y0, x1, y1, ... */
    private static void path(float cx, float cy, int c, float... p) {
        float[] xs = new float[p.length / 2], ys = new float[p.length / 2];
        for (int i = 0; i < xs.length; i++) {
            xs[i] = cx + p[i * 2];
            ys[i] = cy + p[i * 2 + 1];
        }
        Paint.line(xs, ys, xs.length, T, c);
    }

    private static void gear(float cx, float cy, int c) {
        ring(cx, cy, 2.6f, c);
        for (int i = 0; i < 6; i++) {
            double a = Math.PI / 3 * i;
            float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
            path(cx, cy, c, dx * 3.4f, dy * 3.4f, dx * 4.6f, dy * 4.6f);
        }
    }

    private static void key(float cx, float cy, int c) {
        ring(cx - 2.2f, cy, 2.1f, c);
        path(cx, cy, c, -0.1f, 0, 4.6f, 0);
        path(cx, cy, c, 3.4f, 0, 3.4f, 2.1f);
        path(cx, cy, c, 1.8f, 0, 1.8f, 1.6f);
    }

    private static void plus(float cx, float cy, int c) {
        Paint.ring(cx - 4.5f, cy - 4.5f, 9, 9, 2.4f, T, c);
        path(cx, cy, c, -2.2f, 0, 2.2f, 0);
        path(cx, cy, c, 0, -2.2f, 0, 2.2f);
    }

    private static void bars(float cx, float cy, int c) {
        Paint.round(cx - 4.4f, cy + 0.5f, 2.2f, 4, 0.6f, c);
        Paint.round(cx - 1.1f, cy - 2, 2.2f, 6.5f, 0.6f, c);
        Paint.round(cx + 2.2f, cy - 4.5f, 2.2f, 9, 0.6f, c);
    }

    private static void person(float cx, float cy, int c) {
        ring(cx, cy - 2.2f, 1.9f, c);
        path(cx, cy, c, -3.8f, 4.5f, -3.4f, 2.4f, -2, 1.2f, 0, 0.8f, 2, 1.2f, 3.4f, 2.4f, 3.8f, 4.5f);
    }

    private static void tag(float cx, float cy, int c) {
        path(cx, cy, c, -4.3f, -4.3f, 0.6f, -4.3f, 4.5f, -0.4f, -0.4f, 4.5f, -4.3f, 0.6f, -4.3f, -4.3f);
        Paint.dot(cx - 2, cy - 2, 0.9f, c);
    }

    private static void hourglass(float cx, float cy, int c) {
        path(cx, cy, c, -3.2f, -4.5f, 3.2f, -4.5f, -3.2f, 4.5f, 3.2f, 4.5f, -3.2f, -4.5f);
    }

    private static void shield(float cx, float cy, int c) {
        path(cx, cy, c, 0, -4.8f, 3.8f, -3.4f, 3.6f, 0.4f, 0, 4.8f, -3.6f, 0.4f, -3.8f, -3.4f, 0, -4.8f);
    }

    private static void clock(float cx, float cy, int c) {
        ring(cx, cy, 4.2f, c);
        path(cx, cy, c, 0, -2.6f, 0, 0, 2, 1.2f);
    }

    private static void eye(float cx, float cy, int c) {
        path(cx, cy, c, -4.8f, 0, -3, -2.3f, 0, -3.2f, 3, -2.3f, 4.8f, 0, 3, 2.3f, 0, 3.2f, -3, 2.3f, -4.8f, 0);
        Paint.dot(cx, cy, 1.5f, c);
    }

    private static void block(float cx, float cy, int c) {
        Paint.ring(cx - 4, cy - 4, 8, 8, 2, T, c);
        Paint.dot(cx, cy, 1.2f, c);
    }
}
