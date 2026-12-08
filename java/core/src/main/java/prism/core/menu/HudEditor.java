package prism.core.menu;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import prism.api.Logger;

/**
 * The HUD editor: every piece shown (with sample content when it has nothing to show), dragged to
 * move with snapping to the screen and to other pieces, the wheel to resize, right-click to hide.
 * Each piece is anchored to the third of the screen it's dropped in, so it stays put when the window
 * changes size. Client thread only.
 */
final class HudEditor implements View {
    private static final float SNAP = 3, MARGIN = 4, PAD = 2;
    private static final int KEY_ESC = 1, KEY_R = 19, KEY_H = 35, KEY_DELETE = 211,
            KEY_UP = 200, KEY_DOWN = 208, KEY_LEFT = 203, KEY_RIGHT = 205, KEY_LSHIFT = 42, KEY_RSHIFT = 54;

    private final HudService hud;
    private final ScreenFactory screens;
    private final Supplier<String> themeName;
    private final Logger log;
    private Theme T = Theme.CLASSIC;
    private Object minecraft;
    private long openedAt;
    private int W, H, mouseX, mouseY;

    /** Each piece's box this frame (scaled, GUI units): x, y, w, h. */
    private final Map<HudService.Element, float[]> boxes = new IdentityHashMap<>();
    private final List<HudService.Element> order = new ArrayList<>();
    /** Pieces with nothing to show even as an example: drawn as a box with their name in it. */
    private final java.util.Set<HudService.Element> standIns = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private HudService.Element dragging, selected, scaled;
    private float grabX, grabY;
    private long scaledAt;
    private float guideX = Float.NaN, guideY = Float.NaN;
    private boolean changed;
    private final boolean debugLayout = Boolean.getBoolean("prism.menu.debug");
    private String lastLayout = "";
    // the bottom bar's buttons
    private float resetX, doneX, buttonY, resetW, doneW, buttonH;
    /** When "Reset all" was first clicked: it says "Sure?" for 3 s. */
    private long resetAt;

    private boolean armed() { return System.currentTimeMillis() - resetAt < 3000; }

    HudEditor(HudService hud, ScreenFactory screens, Supplier<String> themeName, Logger log) {
        this.hud = hud;
        this.screens = screens;
        this.themeName = themeName;
        this.log = log;
    }

    void open(Object mc) throws Exception {
        minecraft = mc;
        openedAt = System.nanoTime();
        lastLayout = "";   // logged again on every open (debug), even if it looks like last time's
        dragging = selected = scaled = null;
        changed = false;
        screens.open(mc);          // the screen it replaces (the menu) gets its "closed" first
        MenuBridge.attach(this);
        Keys.repeat(true);
    }

    void close(Object mc) {
        try {
            screens.close(mc);
        } catch (Exception e) {
            log.error("closing the HUD editor failed", e);
        }
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void draw(int mx, int my, int width, int height) {
        mouseX = mx;
        mouseY = my;
        W = width;
        H = height;
        try {
            Paint.begin(width);
            T = Theme.named(themeName.get());
            float a = Paint.ease((System.nanoTime() - openedAt) / 1e6f / 160f);
            Paint.fade = a;
            Paint.rect(0, 0, W, H, 0x40000000);
            Paint.rect(W / 2f, 0, Paint.pixel, H, 0x14FFFFFF);
            Paint.rect(0, H / 2f, W, Paint.pixel, 0x14FFFFFF);
            Paint.fade = 1;
            drawPieces(a);
            Paint.fade = a;
            if (!Float.isNaN(guideX)) Paint.rect(guideX - Paint.pixel, 0, Paint.pixel * 2, H, Paint.alpha(T.accent, 0.9f));
            if (!Float.isNaN(guideY)) Paint.rect(0, guideY - Paint.pixel, W, Paint.pixel * 2, Paint.alpha(T.accent, 0.9f));
            drawFrames();
            drawBar();
            if (debugLayout) dumpLayout();
        } catch (Throwable t) {
            log.error("HUD editor drawing failed", t);
            close(minecraft);
        } finally {
            Paint.fade = 1;
            Paint.end();
        }
    }

    private void drawPieces(float a) {
        boxes.clear();
        order.clear();
        for (HudService.Element e : hud.elements()) {
            HudService.Place p = hud.place(e);
            float[] s = e.size(true);
            float w, h;
            if (s == null) {   // nothing to show even as an example: a box to drag
                w = Math.max(40, Text.width(e.label, 6, true) + 12) * p.scale;
                h = 14 * p.scale;
            } else {
                w = s[2];
                h = s[3];
            }
            float[] at = HudService.position(p, w, h, W, H);
            boxes.put(e, new float[] {at[0], at[1], w, h});
            if (s == null) standIns.add(e);
            else standIns.remove(e);
            order.add(e);
            float fade = a * (p.shown ? 1 : 0.35f);
            if (s != null) {
                e.draw(at[0], at[1], fade, true);
            } else {
                Paint.fade = fade;
                Paint.round(at[0], at[1], w, h, 4 * p.scale, Paint.alpha(T.window, 0.8f));
                Text.draw(e.label, at[0] + 6 * p.scale, at[1] + (h - Text.height(6 * p.scale)) / 2, 6 * p.scale, T.muted, true);
                Paint.fade = 1;
            }
        }
    }

    /** Outlines and name tags over the pieces. */
    private void drawFrames() {
        HudService.Element hover = dragging != null ? dragging : at(mouseX, mouseY);
        for (HudService.Element e : order) {
            float[] b = boxes.get(e);
            HudService.Place p = hud.place(e);
            boolean hot = e == hover || e == selected;
            float x = b[0] - PAD, y = b[1] - PAD, w = b[2] + PAD * 2, h = b[3] + PAD * 2;
            if (hot) Paint.round(x, y, w, h, 3, Paint.alpha(T.accent, 0.12f));
            Paint.ring(x, y, w, h, 3, Paint.pixel * (hot ? 2 : 1), hot ? Paint.alpha(T.accent, 0.95f) : 0x8CFFFFFF);

            String label = p.shown ? e.label : e.label + "  ·  hidden";
            boolean scaling = e == scaled && System.currentTimeMillis() - scaledAt < 1200;
            if (scaling) label = Math.round(p.scale * 100) + "%";
            else if (standIns.contains(e) && p.shown && !hot) continue;   // its name is already in the box
            float ts = 5.6f, lh = 9;
            float lw = Text.width(label, ts, true) + 8;
            float lx = Math.max(2, Math.min(W - lw - 2, x));
            float ly = y + h + 2 + lh > H ? y - lh - 2 : y + h + 2;
            if (ly < 0) ly = y + 2;
            Paint.round(lx, ly, lw, lh, 3, hot ? T.accent : 0xB3101018);
            Text.draw(label, lx + 4, ly + (lh - Text.height(ts)) / 2, ts, hot ? T.accentText : 0xFFFFFFFF, true);
        }
    }

    private void drawBar() {
        String hint = "Drag to move  ·  Scroll to resize  ·  Right-click to hide";
        float hs = 6.2f, bs = 6.8f;
        float hw = Text.width(hint, hs, false);
        resetW = Text.width("Reset all", bs, false) + 16;
        doneW = Text.width("Done", bs, true) + 22;
        buttonH = 15;
        float barH = 23, total = 10 + hw + 12 + resetW + 5 + doneW + 4;
        if (total > W * 0.6f) {   // big GUI scale: just the buttons
            hint = "";
            hw = -12;
            total = 10 + resetW + 5 + doneW + 4;
        }
        // where it covers the fewest pieces (kept still while dragging); faded while dragging
        if (dragging == null || barW != total) place(total, barH);
        float bx = barX, by = barY;
        if (dragging != null) Paint.fade *= 0.25f;
        if (T.shadow != 0) Paint.shadow(bx, by, total, barH, 8, 10, 2, T.shadow);
        Paint.round(bx, by, total, barH, 8, T.window);
        if (T.border != 0) Paint.ring(bx, by, total, barH, 8, Paint.pixel, T.border);
        Text.draw(hint, bx + 10, by + (barH - Text.height(hs)) / 2, hs, T.muted, false);
        buttonY = by + (barH - buttonH) / 2;
        resetX = bx + 10 + hw + 12;
        boolean rh = inside(mouseX, mouseY, resetX, buttonY, resetW, buttonH);
        Paint.round(resetX, buttonY, resetW, buttonH, 5, rh ? T.ctrlHover : T.ctrl);
        String reset = armed() ? "Sure?" : "Reset all";
        Text.draw(reset, resetX + (resetW - Text.width(reset, bs, false)) / 2, buttonY + (buttonH - Text.height(bs)) / 2, bs, T.text, false);
        doneX = resetX + resetW + 5;
        boolean dh = inside(mouseX, mouseY, doneX, buttonY, doneW, buttonH);
        if (T.glow != 0) Paint.shadow(doneX, buttonY, doneW, buttonH, 5, 6, T.glow);
        Paint.round(doneX, buttonY, doneW, buttonH, 5, dh ? T.accentHover : T.accent);
        Text.draw("Done", doneX + 11, buttonY + (buttonH - Text.height(bs)) / 2, bs, T.accentText, true);
    }

    /** Same format as the menu's (tests click by id). */
    private void dumpLayout() {
        StringBuilder sb = new StringBuilder();
        for (HudService.Element e : order) {
            float[] b = boxes.get(e);
            sb.append(String.format(java.util.Locale.ROOT, "hud/%s %d %d %d %d%n", e.key,
                    Math.round(b[0]), Math.round(b[1]), Math.round(b[2]), Math.round(b[3])));
        }
        sb.append(String.format(java.util.Locale.ROOT, "hud/reset %d %d %d %d%n", Math.round(resetX), Math.round(buttonY), Math.round(resetW), Math.round(buttonH)));
        sb.append(String.format(java.util.Locale.ROOT, "hud/done %d %d %d %d%n", Math.round(doneX), Math.round(buttonY), Math.round(doneW), Math.round(buttonH)));
        String layout = sb.toString();
        if (layout.equals(lastLayout)) return;
        lastLayout = layout;
        log.info("menu layout\n" + layout + "menu layout end");
    }

    private float barX, barY, barW;

    /** Top centre, else above the hotbar, else the spot that covers the least of any piece. */
    private void place(float w, float h) {
        barW = w;
        float cx = Math.round(W / 2f - w / 2);
        float[][] tries = {{cx, 10}, {cx, H - h - 50}};
        for (float[] t : tries) {
            if (covered(t[0], t[1], w, h) == 0) {
                barX = t[0];
                barY = t[1];
                return;
            }
        }
        float best = Float.MAX_VALUE;
        float[] xs = {cx, 6, W - w - 6};
        for (float y = 4; y <= H - h - 4; y += 2) {
            for (float x : xs) {
                float c = covered(x, y, w, h);
                if (c < best) {
                    best = c;
                    barX = Math.round(x);
                    barY = Math.round(y);
                }
            }
        }
    }

    /** How much of the pieces' boxes the bar would cover there. */
    private float covered(float x, float y, float w, float h) {
        float sum = 0;
        for (float[] b : boxes.values()) {
            float ox = Math.min(x + w, b[0] + b[2] + PAD) - Math.max(x, b[0] - PAD);
            float oy = Math.min(y + h, b[1] + b[3] + PAD) - Math.max(y, b[1] - PAD);
            if (ox > 0 && oy > 0) sum += ox * oy;
        }
        return sum;
    }

        private static boolean inside(float mx, float my, float x, float y, float w, float h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    /** The top piece under the mouse, or null. */
    private HudService.Element at(int mx, int my) {
        for (int i = order.size() - 1; i >= 0; i--) {
            HudService.Element e = order.get(i);
            float[] b = boxes.get(e);
            if (b != null && inside(mx, my, b[0] - PAD, b[1] - PAD, b[2] + PAD * 2, b[3] + PAD * 2)) return e;
        }
        return null;
    }

    // ------------------------------------------------------------------ input

    @Override
    public void mouseClicked(int x, int y, int button) {
        if (button == 0 && inside(x, y, doneX, buttonY, doneW, buttonH)) {
            close(minecraft);
            return;
        }
        if (button == 0 && inside(x, y, resetX, buttonY, resetW, buttonH)) {
            if (!armed()) {   // like the menu's Reset: the second click within 3 s resets
                resetAt = System.currentTimeMillis();
                return;
            }
            resetAt = 0;
            hud.resetAll();
            changed = true;
            save();
            return;
        }
        HudService.Element e = at(x, y);
        selected = e;
        if (e == null) return;
        if (button == 1) {
            HudService.Place p = hud.place(e).copy();
            p.shown = !p.shown;
            hud.setPlace(e, p);
            changed = true;
            save();
        } else if (button == 0) {
            float[] b = boxes.get(e);
            dragging = e;
            grabX = x - b[0];
            grabY = y - b[1];
        }
    }

    @Override
    public void mouseDragged(int x, int y, int button) {
        HudService.Element e = dragging;
        float[] b = e == null ? null : boxes.get(e);
        if (b == null) return;
        float w = b[2], h = b[3];
        float nx = Math.max(0, Math.min(W - w, x - grabX)), ny = Math.max(0, Math.min(H - h, y - grabY));
        guideX = guideY = Float.NaN;
        float[] sx = snap(nx, w, true, e), sy = snap(ny, h, false, e);
        if (sx != null) {
            nx = sx[0];
            guideX = sx[1];
        }
        if (sy != null) {
            ny = sy[0];
            guideY = sy[1];
        }
        HudService.Place p = hud.place(e);
        hud.setPlace(e, HudService.placeAt(nx, ny, w, h, W, H, p.scale, p.shown));
        b[0] = nx;
        b[1] = ny;
        changed = true;
    }

    /**
     * Snaps a box's start, middle or end on one axis to the screen's margins and middle and to the
     * other pieces' edges and middles. Returns {new start, guide line}, or null when nothing is close.
     */
    private float[] snap(float start, float size, boolean xAxis, HudService.Element self) {
        float screen = xAxis ? W : H;
        float best = SNAP + 0.001f;
        float[] out = null;
        List<float[]> targets = new ArrayList<>();   // {line, guide or NaN}
        targets.add(new float[] {MARGIN, Float.NaN});
        targets.add(new float[] {screen - MARGIN, Float.NaN});
        targets.add(new float[] {screen / 2, screen / 2});
        for (HudService.Element o : order) {
            if (o == self || !hud.place(o).shown) continue;
            float[] b = boxes.get(o);
            float s = xAxis ? b[0] : b[1], l = xAxis ? b[2] : b[3];
            targets.add(new float[] {s, s});
            targets.add(new float[] {s + l / 2, s + l / 2});
            targets.add(new float[] {s + l, s + l});
        }
        float[] mine = {start, start + size / 2, start + size};
        for (float[] t : targets) {
            for (float m : mine) {
                float d = Math.abs(m - t[0]);
                if (d < best) {
                    best = d;
                    out = new float[] {start + (t[0] - m), t[1]};
                }
            }
        }
        return out;
    }

    @Override
    public void mouseReleased(int x, int y, int button) {
        if (dragging != null) {
            dragging = null;
            guideX = guideY = Float.NaN;
            save();
        }
    }

    @Override
    public void scrolled(int dir) {
        HudService.Element e = at(mouseX, mouseY);
        if (e == null) return;
        HudService.Place p = hud.place(e).copy();
        float step = shift() ? 0.05f : 0.1f;
        p.scale = HudService.clampScale(Math.round((p.scale + dir * step) * 20) / 20f);
        hud.setPlace(e, p);
        scaled = selected = e;
        scaledAt = System.currentTimeMillis();
        changed = true;
        save();
    }

    private static boolean shift() {
        try {
            return org.lwjgl.input.Keyboard.isKeyDown(KEY_LSHIFT) || org.lwjgl.input.Keyboard.isKeyDown(KEY_RSHIFT);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void keyTyped(char c, int key) {
        boolean arrow = key == KEY_UP || key == KEY_DOWN || key == KEY_LEFT || key == KEY_RIGHT;
        if (Keys.repeated() && !arrow) return;   // held arrows keep nudging; nothing else repeats
        if (key == KEY_ESC) {
            close(minecraft);
            return;
        }
        HudService.Element e = selected;
        if (e == null || boxes.get(e) == null) return;
        if (key == KEY_H || key == KEY_DELETE) {
            HudService.Place p = hud.place(e).copy();
            p.shown = !p.shown;
            hud.setPlace(e, p);
        } else if (key == KEY_R) {
            hud.reset(e);
        } else if (key == KEY_UP || key == KEY_DOWN || key == KEY_LEFT || key == KEY_RIGHT) {
            float[] b = boxes.get(e);
            float step = shift() ? 10 : 1;
            float nx = b[0] + (key == KEY_LEFT ? -step : key == KEY_RIGHT ? step : 0);
            float ny = b[1] + (key == KEY_UP ? -step : key == KEY_DOWN ? step : 0);
            nx = Math.max(0, Math.min(W - b[2], nx));
            ny = Math.max(0, Math.min(H - b[3], ny));
            HudService.Place p = hud.place(e);
            hud.setPlace(e, HudService.placeAt(nx, ny, b[2], b[3], W, H, p.scale, p.shown));
        } else {
            return;
        }
        changed = true;
        save();
    }

    private void save() {
        if (!changed) return;
        changed = false;
        hud.save();
    }

    @Override
    public void closed() {
        Keys.repeat(false);
        dragging = null;
        guideX = guideY = Float.NaN;
        save();
        // these hold plugins' pieces (and through them their class loaders): nothing kept once closed
        boxes.clear();
        order.clear();
        standIns.clear();
        selected = scaled = null;
        if (MenuBridge.attached() == this) MenuBridge.detach();
    }
}
