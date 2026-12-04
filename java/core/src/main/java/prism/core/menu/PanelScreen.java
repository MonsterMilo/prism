package prism.core.menu;

import java.util.Locale;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.hud.Canvas;
import prism.api.hud.Palette;
import prism.api.screen.Panel;

/**
 * A plugin's {@link Panel} in a window in the middle of the screen: the menu's theme, a title,
 * a close button, the content (scrolled with the wheel when it's taller than the screen). Esc closes it.
 */
final class PanelScreen implements View {
    private static final int KEY_ESC = 1;
    private static final float R = 9, PAD = 12, HEAD = 26, TITLE = 10, BODY = 7.5f;

    private final ScreenFactory screens;
    private final Supplier<String> themeName;
    private final Logger log;
    private final CanvasImpl canvas = new CanvasImpl();
    private final boolean debugLayout = Boolean.getBoolean("prism.menu.debug");
    private Object minecraft;
    private volatile Panel panel;
    private long openedAt;
    private float scroll, maxScroll, lastHeight = 60;
    private float cx, cy, cw, ch, bodyTop, bodyH, closeX, closeY;
    private int mouseX, mouseY;
    private Theme T = Theme.CLASSIC;
    private String lastLog = "";

    PanelScreen(ScreenFactory screens, Supplier<String> themeName, Logger log) {
        this.screens = screens;
        this.themeName = themeName;
        this.log = log;
    }

    Panel panel() { return panel; }

    void open(Object mc, Panel p) throws Exception {
        boolean showing = MenuBridge.attached() == this;
        Panel old = panel;
        panel = p;
        scroll = 0;
        lastHeight = 60;
        minecraft = mc;
        if (showing) {   // swap the content, keep the window
            if (old != null && old != p) quietly(old::closed);
            return;
        }
        openedAt = System.nanoTime();
        screens.open(mc);   // the screen it replaces gets its "closed" first
        MenuBridge.attach(this);
    }

    void close(Object mc) {
        try {
            screens.close(mc);
        } catch (Exception e) {
            log.error("closing the window failed", e);
        }
    }

    boolean showing() { return MenuBridge.attached() == this; }

    @Override
    public void draw(int mx, int my, int width, int height) {
        Panel p = panel;
        if (p == null) return;
        mouseX = mx;
        mouseY = my;
        Paint.begin(width);
        try {
            T = Theme.named(themeName.get());
            float a = Paint.ease((System.nanoTime() - openedAt) / 1e6f / 160f);
            Paint.fade = a;
            Paint.rect(0, 0, width, height, T.dim);
            float want = p.width();
            cw = Math.max(120, Math.min(Float.isNaN(want) ? 300 : want, width - 24 - 2 * PAD)) + 2 * PAD;
            ch = Math.min(height - 24, HEAD + lastHeight + PAD);
            cx = Math.round((width - cw) / 2);
            cy = Math.round((height - ch) / 2 + (1 - a) * 6);
            if (T.shadow != 0) Paint.shadow(cx, cy, cw, ch, R, 18, 4, T.shadow);
            if (T.glow != 0) Paint.shadow(cx, cy, cw, ch, R, 8, Paint.alpha(T.glow, 0.3f));
            Paint.blurBehind(cx, cy, cw, ch, R);
            Paint.round(cx, cy, cw, ch, R, T.window);
            if (T.border != 0) Paint.ring(cx, cy, cw, ch, R, Math.max(Paint.pixel, 0.5f), T.border);
            if (T.topLine != null) Paint.hGradient(cx + 12, cy, cw - 24, Math.max(Paint.pixel, 0.75f), T.topLine);
            Text.draw(Text.fit(p.title(), cw - 2 * PAD - 22, TITLE, true), cx + PAD, cy + (HEAD - Text.height(TITLE)) / 2 + 1, TITLE, T.text, true);
            closeX = cx + cw - PAD - 14;
            closeY = cy + (HEAD - 14) / 2 + 1;
            boolean hc = over(closeX, closeY, 14, 14);
            Paint.round(closeX, closeY, 14, 14, 5, hc ? T.ctrlHover : T.ctrl);
            Text.draw("×", closeX + (14 - Text.width("×", BODY, true)) / 2, closeY + (14 - Text.height(BODY)) / 2, BODY, T.muted, true);
            Paint.rect(cx + PAD, cy + HEAD, cw - 2 * PAD, Paint.pixel, T.light ? 0x140F1A2A : 0x14FFFFFF);

            bodyTop = cy + HEAD + 6;
            bodyH = ch - HEAD - 6 - PAD / 2;
            float bx = cx + PAD, bw = cw - 2 * PAD;
            boolean in = over(bx, bodyTop, bw, bodyH);
            Paint.clip(cx, bodyTop, cw, bodyH);
            canvas.place(bx, bodyTop - scroll, 1, a, T);
            Recorder rec = debugLayout ? new Recorder(canvas) : null;
            float h;
            try {
                h = p.draw(rec != null ? rec : canvas, bw, in ? mx - bx : Float.NaN, in ? my - bodyTop + scroll : Float.NaN);
            } finally {
                canvas.done();
                Paint.unclip();
            }
            lastHeight = Math.max(10, Float.isNaN(h) ? 10 : h);
            maxScroll = Math.max(0, lastHeight - bodyH);
            scroll = Math.max(0, Math.min(maxScroll, scroll));
            if (maxScroll > 0) {
                float barH = Math.max(14, bodyH * bodyH / (bodyH + maxScroll));
                float barY = bodyTop + (bodyH - barH) * (scroll / maxScroll);
                Paint.round(cx + cw - 5, barY, 2, barH, 1, T.light ? 0x40000000 : 0x66FFFFFF);
            }
            if (rec != null) dump(p, rec);
        } catch (Throwable t) {
            log.error("a window failed to draw", t);
            close(minecraft);
        } finally {
            Paint.fade = 1;
            Paint.end();
        }
    }

    private boolean over(float x, float y, float w, float h) {
        return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    @Override
    public void mouseClicked(int x, int y, int button) {
        mouseX = x;
        mouseY = y;
        Panel p = panel;
        if (p == null) return;
        if (button == 0 && over(closeX, closeY, 14, 14)) {
            close(minecraft);
            return;
        }
        if (button == 0 && !over(cx, cy, cw, ch)) {   // a click outside the window closes it
            close(minecraft);
            return;
        }
        if (over(cx + PAD, bodyTop, cw - 2 * PAD, bodyH)) {
            float px = x - cx - PAD, py = y - bodyTop + scroll;
            quietly(() -> p.click(px, py, button));
        }
    }

    @Override public void mouseReleased(int x, int y, int button) {}

    @Override public void mouseDragged(int x, int y, int button) {}

    @Override
    public void keyTyped(char c, int key) {
        Panel p = panel;
        if (key == KEY_ESC || p == null) {
            close(minecraft);
            return;
        }
        quietly(() -> p.key(c, key));
    }

    @Override
    public void scrolled(int dir) { scroll = Math.max(0, Math.min(maxScroll, scroll - dir * 20)); }

    @Override
    public void closed() {
        Panel p = panel;
        panel = null;
        lastLog = "";
        if (p != null) quietly(p::closed);
        if (MenuBridge.attached() == this) MenuBridge.detach();
    }

    private void quietly(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            log.error("a window's plugin failed", t);
        }
    }

    /** Tests: the window's buttons and the text it shows, when they change. */
    private void dump(Panel p, Recorder rec) {
        String s = String.format(Locale.ROOT, "panel/close %d %d 14 14%npanel/body %d %d %d %d%npanel/title %s%npanel/text %s%n",
                Math.round(closeX), Math.round(closeY), Math.round(cx + PAD), Math.round(bodyTop), Math.round(cw - 2 * PAD), Math.round(bodyH),
                p.title(), rec.texts);
        if (s.equals(lastLog)) return;
        lastLog = s;
        log.info("menu layout\n" + s + "menu layout end");
    }

    /** A canvas that notes the text drawn (tests). */
    private static final class Recorder implements Canvas {
        final Canvas c;
        final StringBuilder texts = new StringBuilder();

        Recorder(Canvas c) { this.c = c; }

        @Override
        public float text(String text, float x, float y, float size, int color, boolean bold) {
            if (text != null && !text.isEmpty()) texts.append(texts.length() == 0 ? "" : " | ").append(text);
            return c.text(text, x, y, size, color, bold);
        }

        @Override public float textWidth(String text, float size, boolean bold) { return c.textWidth(text, size, bold); }
        @Override public float lineHeight(float size) { return c.lineHeight(size); }
        @Override public String fit(String text, float maxWidth, float size, boolean bold) { return c.fit(text, maxWidth, size, bold); }
        @Override public void rect(float x, float y, float w, float h, int color) { c.rect(x, y, w, h, color); }
        @Override public void round(float x, float y, float w, float h, float radius, int color) { c.round(x, y, w, h, radius, color); }
        @Override public void outline(float x, float y, float w, float h, float r, float t, int color) { c.outline(x, y, w, h, r, t, color); }
        @Override public void shadow(float x, float y, float w, float h, float r, float s, int color) { c.shadow(x, y, w, h, r, s, color); }
        @Override public void gradient(float x, float y, float w, float h, float r, int l, int rt) { c.gradient(x, y, w, h, r, l, rt); }
        @Override public void line(float[] xs, float[] ys, float t, int color) { c.line(xs, ys, t, color); }
        @Override public void area(float[] xs, float[] ys, float b, int top, int under) { c.area(xs, ys, b, top, under); }
        @Override public Palette palette() { return c.palette(); }
        @Override public float pixel() { return c.pixel(); }
        @Override public void alpha(float alpha) { c.alpha(alpha); }
    }
}
