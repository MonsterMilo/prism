package prism.core.menu;

import prism.api.hud.Canvas;
import prism.api.hud.Palette;

/**
 * A HUD piece's {@link Canvas}: moves and scales every call by hand instead of with a GL matrix, so
 * text is rasterised at its final pixel size and stays sharp at any piece scale. Only used between
 * {@link Paint#begin} and {@link Paint#end}, on the client thread.
 */
final class CanvasImpl implements Canvas {
    private float ox, oy, s = 1, baseFade = 1;
    private Theme theme = Theme.CLASSIC;
    private final PaletteImpl palette = new PaletteImpl();

    /** Places the next piece: its top left at (x, y) GUI units, drawn at {@code scale}, everything faded by {@code fade}. */
    void place(float x, float y, float scale, float fade, Theme t) {
        ox = x;
        oy = y;
        s = scale;
        baseFade = fade;
        Paint.fade = fade;
        theme = t;
    }

    /** Puts the alpha back after a piece. */
    void done() { Paint.fade = 1; }

    private float X(float x) { return ox + x * s; }

    private float Y(float y) { return oy + y * s; }

    /** Tests: when set, every text drawn is added here. */
    StringBuilder record;

    @Override
    public float text(String text, float x, float y, float size, int color, boolean bold) {
        if (text == null || text.isEmpty() || size <= 0) return 0;
        if (record != null) record.append(record.length() == 0 ? "" : " | ").append(text);
        return Text.draw(theme.light ? readable(text) : text, X(x), Y(y), size * s, color, bold) / s;
    }

    /** On a light theme, chat colours that vanish on white get their darker twin (white becomes the text colour). */
    static String readable(String text) {
        if (text.indexOf('\u00A7') < 0) return text;
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            out.append(c);
            if (c != '\u00A7' || i + 1 >= text.length()) continue;
            char code = Character.toLowerCase(text.charAt(++i));
            int at = "feab7".indexOf(code);
            out.append(at < 0 ? code : "r6238".charAt(at));
        }
        return out.toString();
    }

    @Override
    public float textWidth(String text, float size, boolean bold) {
        if (text == null || text.isEmpty() || size <= 0) return 0;
        return Text.width(text, size * s, bold) / s;
    }

    @Override
    public float lineHeight(float size) { return size <= 0 ? 0 : Text.height(size * s) / s; }

    @Override
    public String fit(String text, float maxWidth, float size, boolean bold) {
        if (text == null) return "";
        return Text.fit(text, maxWidth * s, size * s, bold);
    }

    @Override
    public void rect(float x, float y, float w, float h, int color) { Paint.rect(X(x), Y(y), w * s, h * s, color); }

    @Override
    public void round(float x, float y, float w, float h, float radius, int color) {
        Paint.round(X(x), Y(y), w * s, h * s, radius * s, color);
    }

    @Override
    public void outline(float x, float y, float w, float h, float radius, float thickness, int color) {
        Paint.ring(X(x), Y(y), w * s, h * s, radius * s, thickness * s, color);
    }

    @Override
    public void shadow(float x, float y, float w, float h, float radius, float spread, int color) {
        Paint.shadow(X(x), Y(y), w * s, h * s, radius * s, spread * s, color);
    }

    @Override
    public void gradient(float x, float y, float w, float h, float radius, int left, int right) {
        Paint.roundGradient(X(x), Y(y), w * s, h * s, radius * s, left, right);
    }

    @Override
    public Palette palette() { return palette; }

    @Override
    public void line(float[] xs, float[] ys, float thickness, int color) {
        int n = Math.min(xs.length, ys.length);
        float[] px = new float[n], py = new float[n];
        for (int i = 0; i < n; i++) {
            px[i] = X(xs[i]);
            py[i] = Y(ys[i]);
        }
        Paint.line(px, py, n, thickness * s, color);
    }

    @Override
    public void area(float[] xs, float[] ys, float bottom, int topColor, int bottomColor) {
        int n = Math.min(xs.length, ys.length);
        float[] px = new float[n], py = new float[n];
        for (int i = 0; i < n; i++) {
            px[i] = X(xs[i]);
            py[i] = Y(ys[i]);
        }
        Paint.area(px, py, n, Y(bottom), topColor, bottomColor);
    }

    @Override
    public float pixel() { return Paint.pixel / s; }

    @Override
    public void alpha(float alpha) { Paint.fade = baseFade * Math.max(0, Math.min(1, alpha)); }

    /** The theme's colours, read live (the theme can change while a piece holds this). */
    private final class PaletteImpl implements Palette {
        @Override public String name() { return theme.name; }
        @Override public boolean light() { return theme.light; }
        @Override public int card() { return theme.window; }
        @Override public int border() { return theme.cardBorder; }
        @Override public int text() { return theme.text; }
        @Override public int muted() { return theme.muted; }
        @Override public int faint() { return theme.faint; }
        @Override public int accent() { return theme.accent; }
        @Override public int accentText() { return theme.accentText; }
        @Override public int shadow() { return theme.shadow; }
        @Override public int good() { return theme.good; }
        @Override public int bad() { return theme.bad; }
    }
}
