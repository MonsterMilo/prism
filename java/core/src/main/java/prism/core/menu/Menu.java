package prism.core.menu;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import prism.api.Logger;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.settings.SettingType;
import prism.api.settings.Settings;

/**
 * The in-game menu: a sidebar with Prism and every plugin, and the selected page's settings.
 * Changes apply and save at once. Runs on the client thread only (it's driven by the screen).
 */
public final class Menu {
    // colours (ARGB)
    static final int BG = 0xFF17141F, SIDEBAR = 0xFF110F18, CARD = 0xFF211D2C, CARD_HOVER = 0xFF282336;
    static final int TEXT = 0xFFEDEAF5, MUTED = 0xFF9A94A8, FAINT = 0xFF5E586C, ACCENT = 0xFFB37DFF;
    static final int ACCENT_DIM = 0xFF3B2D57, GOOD = 0xFF6DD68C, BAD = 0xFFFF6B6B, TRACK = 0xFF3A3548;
    static final int PINK = 0xFFFF7AD9, PURPLE = 0xFF9B6BFF, CYAN = 0xFF4FD1FF;
    static final float TITLE = 12f, BODY = 7.5f, SMALL = 6.2f;
    private static final int[] PALETTE = {
        0xFFFFFFFF, 0xFFB37DFF, 0xFFFF7AD9, 0xFF4FD1FF, 0xFF6DD68C, 0xFFFFD166,
        0xFFFF9F43, 0xFFFF6B6B, 0xFF55FFFF, 0xFFAAAAAA, 0xFF555555, 0xFF000000,
    };

    private final MenuModel model;
    private final ScreenFactory screens;
    private final Logger log;
    private final boolean debugLayout = Boolean.getBoolean("prism.menu.debug");
    private Object minecraft;

    private static String selected = "prism";   // kept between opens
    private long openedAt;
    private float scroll, maxScroll;

    // input state
    private final List<Hit> hits = new ArrayList<>();
    private boolean inBody;
    private Hit dragging;
    private String focused;          // "page/key" of the text field being edited
    private final StringBuilder typed = new StringBuilder();
    private String capturing;        // "page/key" of the key binding waiting for a key
    private String colorOpen;        // "page/key" whose palette is open
    private float paletteX, paletteY;
    private Setting<?> paletteSetting;
    private int mouseX, mouseY;
    private String lastLayout = "";

    Menu(MenuModel model, ScreenFactory screens, Logger log) {
        this.model = model;
        this.screens = screens;
        this.log = log;
    }

    // ------------------------------------------------------------------ open / close

    void open(Object mc) throws Exception {
        screens.init();
        minecraft = mc;
        openedAt = System.nanoTime();
        focused = capturing = colorOpen = null;
        dragging = null;
        MenuBridge.attach(this);
        screens.open(mc);
    }

    boolean isOpen(Object mc) { return screens.isOpen(mc); }

    boolean anyScreen(Object mc) { return screens.anyScreen(mc); }

    void close() {
        commitText();
        try {
            if (minecraft != null) screens.close(minecraft);
        } catch (Exception e) {
            log.error("closing the menu failed", e);
        }
    }

    void closed() {
        commitText();
        dragging = null;
    }

    // ------------------------------------------------------------------ drawing

    private static final class Hit {
        final String id;
        final float x, y, w, h;
        final Runnable click;
        final boolean body;  // inside the scrolling area: only clickable where it's visible
        Setting<?> slider;   // set for sliders (dragging)

        Hit(String id, float x, float y, float w, float h, Runnable click, boolean body) {
            this.body = body;
            this.id = id;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.click = click;
        }

        boolean contains(float px, float py) { return px >= x && px < x + w && py >= y && py < y + h; }
    }

    private Hit hit(String id, float x, float y, float w, float h, Runnable click) {
        Hit h2 = new Hit(id, x, y, w, h, click, inBody);
        hits.add(h2);
        return h2;
    }

    private boolean hover(float x, float y, float w, float h) {
        return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    void draw(int mx, int my, int width, int height) {
        mouseX = mx;
        mouseY = my;
        hits.clear();
        inBody = false;
        try {
            Paint.begin(width);
            Paint.fade = Paint.ease((System.nanoTime() - openedAt) / 1e6f / 140f);
            drawAll(width, height);
        } catch (Throwable t) {
            log.error("menu drawing failed", t);
            close();
        } finally {
            Paint.fade = 1;
            Paint.end();
        }
        if (debugLayout) dumpLayout();
    }

    private void drawAll(int W, int H) {
        float opacity = model.opacity();
        Paint.rect(0, 0, W, H, 0x55000000);
        float ww = clamp(W * 0.8f, 300, 520), wh = clamp(H * 0.84f, 190, 320);
        float rise = (1 - Paint.fade) * 6;
        float wx = Math.round((W - ww) / 2), wy = Math.round((H - wh) / 2 + rise);
        float sw = Math.round(clamp(ww * 0.27f, 96, 140));

        Paint.round(wx, wy, ww, wh, 8, Paint.alpha(BG, opacity));
        Paint.round(wx, wy, sw, wh, 8, Paint.alpha(SIDEBAR, opacity));
        Paint.rect(wx + sw - 8, wy, 8, wh, Paint.alpha(SIDEBAR, opacity));
        Paint.hGradient(wx + 10, wy, ww - 20, Math.max(Paint.pixel, 0.75f), PINK, PURPLE, CYAN);

        List<MenuModel.Page> pages = model.pages();
        MenuModel.Page page = null;
        for (MenuModel.Page p : pages) if (p.id().equals(selected)) page = p;
        if (page == null && !pages.isEmpty()) {
            page = pages.get(0);
            selected = page.id();
        }

        drawSidebar(pages, wx, wy, sw, wh);
        if (page != null) drawPage(page, wx + sw + 12, wy + 10, ww - sw - 24, wh - 20);
        drawPalette();
    }

    private void drawSidebar(List<MenuModel.Page> pages, float x, float y, float w, float h) {
        Paint.gem(x + 15, y + 19, 11);
        Text.draw("Prism", x + 25, y + 10, 9.5f, TEXT, true);
        Text.draw("v" + model.version(), x + 25, y + 21, SMALL, MUTED, false);
        float iy = y + 38;
        float listBottom = y + h - 20;
        for (MenuModel.Page p : pages) {
            if (iy + 16 > listBottom) break;
            boolean sel = p.id().equals(selected);
            boolean hov = hover(x + 6, iy, w - 12, 16);
            if (sel || hov) Paint.round(x + 6, iy, w - 12, 16, 4, sel ? ACCENT_DIM : 0xFF1C1926);
            int dot = p.error() != null ? BAD : !p.enabled() ? FAINT : p.toggleable() ? GOOD : ACCENT;
            Paint.circle(x + 13, iy + 8, 1.8f, dot);
            Text.draw(Text.fit(p.title(), w - 30, BODY, sel), x + 19, iy + (16 - Text.height(BODY)) / 2, BODY,
                    sel ? TEXT : (p.enabled() ? 0xFFCFCADB : MUTED), sel);
            String id = p.id();
            hit("page:" + id, x + 6, iy, w - 12, 16, () -> select(id));
            iy += 17;
        }
        Text.draw("Esc to close", x + 10, y + h - 14, SMALL, FAINT, false);
    }

    private void select(String id) {
        if (id.equals(selected)) return;
        commitText();
        selected = id;
        scroll = 0;
        capturing = colorOpen = null;
    }

    private void drawPage(MenuModel.Page page, float x, float y, float w, float h) {
        // header
        Text.draw(Text.fit(page.title(), w - 40, TITLE, true), x, y, TITLE, TEXT, true);
        float sub = y + Text.height(TITLE) + 1;
        String subtitle = page.subtitle() == null ? "" : page.subtitle();
        if (!subtitle.isEmpty()) Text.draw(Text.fit(subtitle, w - 40, SMALL + 0.6f, false), x, sub, SMALL + 0.6f, MUTED, false);
        if (page.toggleable()) {
            boolean on = page.enabled();
            float sx = x + w - 20, sy = y + 3;
            drawSwitch(sx, sy, on);
            hit("toggle:" + page.id(), sx - 2, sy - 2, 22, 14, () -> page.setEnabled(!on));
        }
        float top = sub + Text.height(SMALL) + 8;
        float footer = 18;
        float bodyH = h - (top - y) - footer;

        // footer
        Text.draw("Saves instantly", x, y + h - 11, SMALL, FAINT, false);
        float dw = 34, dx = x + w - dw, dy = y + h - 14;
        boolean dh = hover(dx, dy, dw, 13);
        Paint.round(dx, dy, dw, 13, 4, dh ? 0xFFC293FF : ACCENT);
        Text.draw("Done", dx + (dw - Text.width("Done", BODY, true)) / 2, dy + (13 - Text.height(BODY)) / 2, BODY, 0xFF1A1426, true);
        hit("done", dx, dy, dw, 13, this::close);

        // body
        if (page.error() != null) {
            message("§c" + page.error(), x, top, w);
            return;
        }
        Settings settings = page.settings();
        if (!page.enabled() || settings == null) {
            message(page.title() + " is off. Turn it on to change its settings.", x, top, w);
            return;
        }
        List<Section> sections = settings.sections();
        if (sections.isEmpty()) {
            message("No settings.", x, top, w);
            return;
        }
        Paint.clip(x - 2, top, w + 4, bodyH);
        inBody = true;
        float cy = top - scroll;
        for (Section sec : sections) {
            List<Setting<?>> items = new ArrayList<>();
            for (Setting<?> s : settings.all()) if (s.key().startsWith(sec.key() + ".")) items.add(s);
            if (items.isEmpty()) continue;
            String desc = sec.description();
            float headH = 12 + (desc.isEmpty() ? 0 : 8);
            float cardH = headH + 4;
            for (Setting<?> s : items) cardH += rowHeight(s);
            Paint.round(x, cy, w, cardH, 6, CARD);
            Text.draw(sec.label(), x + 8, cy + 6, BODY, ACCENT, true);
            if (!desc.isEmpty()) Text.draw(Text.fit(desc, w - 16, SMALL, false), x + 8, cy + 15, SMALL, MUTED, false);
            float ry = cy + headH + 2;
            for (Setting<?> s : items) {
                float rh = rowHeight(s);
                boolean visible = ry + rh > top && ry < top + bodyH;
                drawRow(page, s, x, ry, w, rh, visible, top, bodyH);
                ry += rh;
            }
            cy += cardH + 6;
        }
        Paint.unclip();
        inBody = false;
        maxScroll = Math.max(0, (cy + scroll) - top - 6 - bodyH);
        scroll = clamp(scroll, 0, maxScroll);
        if (maxScroll > 0) {   // scroll bar
            float barH = Math.max(14, bodyH * bodyH / (bodyH + maxScroll));
            float barY = top + (bodyH - barH) * (scroll / maxScroll);
            Paint.round(x + w + 3, barY, 2, barH, 1, 0x66FFFFFF);
        }
        bodyTop = top;
        bodyBottom = top + bodyH;
        bodyX = x;
        bodyW = w;
    }

    private float bodyTop, bodyBottom, bodyX, bodyW;

    private void message(String text, float x, float y, float w) {
        Text.draw(Text.fit(text, w, BODY, false), x, y + 4, BODY, MUTED, false);
    }

    private static float rowHeight(Setting<?> s) { return s.description().isEmpty() ? 17 : 24; }

    private void drawRow(MenuModel.Page page, Setting<?> s, float x, float y, float w, float h, boolean visible,
                         float clipTop, float clipH) {
        String id = page.id() + "/" + s.key();
        boolean rowHover = hover(x + 3, y, w - 6, h) && mouseY >= clipTop && mouseY < clipTop + clipH;
        if (rowHover) Paint.round(x + 3, y, w - 6, h, 4, CARD_HOVER);
        // a switch is small: its label and description may use the rest of the row
        float labelW = s.type() == SettingType.TOGGLE ? w - 52 : w * 0.5f;
        float ly = y + (s.description().isEmpty() ? (h - Text.height(BODY)) / 2 : 4);
        Text.draw(Text.fit(s.label(), labelW, BODY, false), x + 8, ly, BODY, TEXT, false);
        if (!s.description().isEmpty()) {
            Text.draw(Text.fit(s.description(), labelW, SMALL, false), x + 8, ly + Text.height(BODY), SMALL, MUTED, false);
        }
        float right = x + w - 8, cy = y + h / 2;
        boolean clickable = visible;
        switch (s.type()) {
            case TOGGLE: {
                @SuppressWarnings("unchecked") Setting<Boolean> b = (Setting<Boolean>) s;
                boolean on = Boolean.TRUE.equals(b.get());
                drawSwitch(right - 18, cy - 5, on);
                if (clickable) hit(id, right - 20, cy - 7, 22, 14, () -> b.set(!on));
                break;
            }
            case SLIDER: drawSlider(id, s, right, cy, clickable); break;
            case CHOICE: drawChoice(page, id, s, right, cy, clickable, x + 8 + labelW + 6); break;
            case TEXT: drawTextField(id, s, right, cy, clickable); break;
            case KEY: drawKey(id, s, right, cy, clickable); break;
            case COLOR: drawColor(id, s, right, cy, clickable); break;
            case BUTTON: {
                float bw = Text.width(s.label(), BODY, true) + 14;
                boolean bh = hover(right - bw, cy - 6.5f, bw, 13);
                Paint.round(right - bw, cy - 6.5f, bw, 13, 4, bh ? 0xFF4A3970 : ACCENT_DIM);
                Text.draw(s.label(), right - bw + 7, cy - Text.height(BODY) / 2, BODY, TEXT, true);
                String key = s.key();
                if (clickable) hit(id, right - bw, cy - 6.5f, bw, 13, () -> page.press(key));
                break;
            }
            default: break;
        }
    }

    private void drawSwitch(float x, float y, boolean on) {
        Paint.round(x, y, 18, 10, 5, on ? ACCENT : TRACK);
        Paint.circle(on ? x + 13 : x + 5, y + 5, 3.6f, 0xFFFFFFFF);
    }

    private void drawSlider(String id, Setting<?> s, float right, float cy, boolean clickable) {
        double v = ((Number) s.get()).doubleValue();
        String val = s.get() instanceof Integer ? String.valueOf(s.get()) : trimNumber(v, s.step());
        float valW = 26, tw = 84, tx = right - valW - tw - 4;
        double t = s.max() > s.min() ? (v - s.min()) / (s.max() - s.min()) : 0;
        Paint.round(tx, cy - 1.5f, tw, 3, 1.5f, TRACK);
        Paint.roundGradient(tx, cy - 1.5f, (float) (tw * t), 3, 1.5f, PURPLE, CYAN);
        float kx = tx + (float) (tw * t);
        boolean active = dragging != null && id.equals(dragging.id);
        Paint.circle(kx, cy, active ? 4.6f : 4f, 0xFFFFFFFF);
        Text.draw(val, right - Text.width(val, BODY, false), cy - Text.height(BODY) / 2, BODY, TEXT, false);
        if (clickable) {
            Hit h = hit(id, tx - 4, cy - 6, tw + 8, 12, null);
            h.slider = s;
            sliderX.put(id, new float[] {tx, tw});
        }
    }

    private final java.util.Map<String, float[]> sliderX = new java.util.HashMap<>();

    @SuppressWarnings("unchecked")
    private void slide(Hit h, float mx) {
        float[] geo = sliderX.get(h.id);
        if (geo == null) return;
        Setting<?> s = h.slider;
        double t = clamp((mx - geo[0]) / geo[1], 0, 1);
        double v = s.min() + t * (s.max() - s.min());
        if (s.get() instanceof Integer) ((Setting<Integer>) s).set((int) Math.round(v));
        else ((Setting<Double>) s).set(v);
    }

    private static String trimNumber(double v, double step) {
        int places = Math.max(0, java.math.BigDecimal.valueOf(step).stripTrailingZeros().scale());
        return String.format(Locale.ROOT, "%." + places + "f", v);
    }

    private void drawChoice(MenuModel.Page page, String id, Setting<?> s, float right, float cy, boolean clickable, float minX) {
        List<String> opts = s.options(), labels = s.optionLabels();
        Object cur = s.get();
        String curName = cur instanceof Enum ? ((Enum<?>) cur).name() : String.valueOf(cur);
        int sel = Math.max(0, opts.indexOf(curName));
        float total = 4;
        for (String l : labels) total += Text.width(l, BODY, false) + 10;
        String key = s.key();
        if (opts.size() <= 4 && right - total >= minX) {   // segmented control
            float x = right - total, h = 13;
            Paint.round(x, cy - h / 2, total, h, 5, 0xFF16131E);
            float ix = x + 2;
            for (int i = 0; i < opts.size(); i++) {
                float iw = Text.width(labels.get(i), BODY, false) + 10;
                boolean on = i == sel;
                if (on) Paint.round(ix, cy - h / 2 + 1.5f, iw, h - 3, 4, ACCENT);
                else if (hover(ix, cy - h / 2, iw, h)) Paint.round(ix, cy - h / 2 + 1.5f, iw, h - 3, 4, 0xFF2A2538);
                Text.draw(labels.get(i), ix + 5, cy - Text.height(BODY) / 2, BODY, on ? 0xFF1A1426 : MUTED, on);
                String opt = opts.get(i);
                if (clickable) hit(id + "#" + opt, ix, cy - h / 2, iw, h, () -> page.setText(key, opt));
                ix += iw;
            }
        } else {   // too many or too wide: a button that cycles (right-click goes back)
            String label = "< " + labels.get(sel) + " >";
            float bw = Text.width(label, BODY, false) + 12;
            boolean bh = hover(right - bw, cy - 6.5f, bw, 13);
            Paint.round(right - bw, cy - 6.5f, bw, 13, 4, bh ? 0xFF2A2538 : 0xFF16131E);
            Text.draw(label, right - bw + 6, cy - Text.height(BODY) / 2, BODY, TEXT, false);
            String next = opts.get((sel + 1) % opts.size());
            if (clickable) hit(id, right - bw, cy - 6.5f, bw, 13, () -> page.setText(key, next));
            prevChoice.put(id, () -> page.setText(key, opts.get((sel - 1 + opts.size()) % opts.size())));
        }
    }

    private final java.util.Map<String, Runnable> prevChoice = new java.util.HashMap<>();

    private void drawTextField(String id, Setting<?> s, float right, float cy, boolean clickable) {
        float fw = 100, fh = 13, fx = right - fw;
        boolean editing = id.equals(focused);
        Paint.round(fx, cy - fh / 2, fw, fh, 4, editing ? ACCENT : 0xFF3A3548);
        Paint.round(fx + 0.75f, cy - fh / 2 + 0.75f, fw - 1.5f, fh - 1.5f, 3.5f, 0xFF16131E);
        String shown = editing ? typed.toString() : String.valueOf(s.get());
        float maxW = fw - 10;
        String visible = shown;
        while (Text.width(visible, BODY, false) > maxW && visible.length() > 0) visible = visible.substring(1);
        float tw = Text.draw(visible, fx + 5, cy - Text.height(BODY) / 2, BODY, TEXT, false);
        if (editing && (System.nanoTime() / 500_000_000L) % 2 == 0) {
            Paint.rect(fx + 5 + tw + 0.5f, cy - 4, Math.max(Paint.pixel, 0.6f), 8, TEXT);
        }
        if (clickable) hit(id, fx, cy - fh / 2, fw, fh, () -> {
            if (!id.equals(focused)) {
                commitText();
                focused = id;
                focusedSetting = s;
                typed.setLength(0);
                typed.append(String.valueOf(s.get()));
            }
        });
    }

    private Setting<?> focusedSetting;

    @SuppressWarnings("unchecked")
    private void commitText() {
        if (focused == null) return;
        Setting<String> s = (Setting<String>) focusedSetting;
        focused = null;
        focusedSetting = null;
        try {
            if (s != null && !typed.toString().equals(s.get())) s.set(typed.toString());
        } catch (RuntimeException e) {
            log.warn("setting " + s.key() + ": " + e.getMessage());
        }
    }

    private void drawKey(String id, Setting<?> s, float right, float cy, boolean clickable) {
        boolean waiting = id.equals(capturing);
        String label = waiting ? "Press a key" : Keys.name((Integer) s.get());
        float bw = Math.max(40, Text.width(label, BODY, false) + 14);
        Paint.round(right - bw, cy - 6.5f, bw, 13, 4, waiting ? ACCENT : (hover(right - bw, cy - 6.5f, bw, 13) ? 0xFF2A2538 : 0xFF16131E));
        Text.draw(label, right - bw + (bw - Text.width(label, BODY, false)) / 2, cy - Text.height(BODY) / 2, BODY,
                waiting ? 0xFF1A1426 : TEXT, waiting);
        if (clickable) hit(id, right - bw, cy - 6.5f, bw, 13, () -> {
            commitText();
            capturing = id.equals(capturing) ? null : id;
            capturingSetting = s;
        });
    }

    private Setting<?> capturingSetting;

    private void drawColor(String id, Setting<?> s, float right, float cy, boolean clickable) {
        int argb = (Integer) s.get();
        float sw = 20, sh = 11, sx = right - sw;
        Paint.round(sx, cy - sh / 2, sw, sh, 3, 0xFF3A3548);
        Paint.round(sx + 1, cy - sh / 2 + 1, sw - 2, sh - 2, 2.5f, argb | 0xFF000000);
        if (clickable) hit(id, sx, cy - sh / 2, sw, sh, () -> {
            colorOpen = id.equals(colorOpen) ? null : id;
            paletteSetting = s;
            paletteX = right;
            paletteY = cy + sh / 2 + 3;
        });
        if (id.equals(colorOpen)) {
            paletteX = right;
            paletteY = cy + sh / 2 + 3;
        }
    }

    /** The colour palette pops over everything else, so it's drawn last. */
    @SuppressWarnings("unchecked")
    private void drawPalette() {
        if (colorOpen == null || paletteSetting == null) return;
        int cols = 6, cell = 12;
        float pw = cols * cell + 6, ph = (PALETTE.length / cols) * cell + 6;
        float px = paletteX - pw, py = paletteY;
        Paint.round(px, py, pw, ph, 5, 0xFF0E0C14);
        Setting<Integer> s = (Setting<Integer>) paletteSetting;
        int alphaBits = s.get() & 0xFF000000;
        for (int i = 0; i < PALETTE.length; i++) {
            float cx = px + 3 + (i % cols) * cell, cy = py + 3 + (i / cols) * cell;
            int c = PALETTE[i];
            boolean cur = (s.get() & 0xFFFFFF) == (c & 0xFFFFFF);
            if (cur) Paint.round(cx, cy, cell, cell, 3, ACCENT);
            Paint.round(cx + 1.5f, cy + 1.5f, cell - 3, cell - 3, 2, c);
            int pick = alphaBits == 0 ? c : (alphaBits | (c & 0xFFFFFF));
            hit(colorOpen + "#" + Integer.toHexString(c), cx, cy, cell, cell, () -> {
                s.set(pick);
                colorOpen = null;
            });
        }
    }

    // ------------------------------------------------------------------ input

    void mouseClicked(int x, int y, int button) {
        mouseX = x;
        mouseY = y;
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            if (!h.contains(x, y)) continue;
            if (h.body && (y < bodyTop || y >= bodyBottom)) continue;   // scrolled out of view
            if (!(h.id.equals(focused))) commitText();
            if (!h.id.startsWith(String.valueOf(colorOpen))) colorOpen = null;
            if (button == 1) {
                Runnable back = prevChoice.get(h.id);
                if (back != null) back.run();
                return;
            }
            if (button != 0) return;
            if (h.slider != null) {
                dragging = h;
                slide(h, x);
            } else if (h.click != null) {
                h.click.run();
            }
            return;
        }
        commitText();
        colorOpen = null;
        capturing = null;
    }

    void mouseDragged(int x, int y, int button) {
        if (dragging != null) slide(dragging, x);
    }

    void mouseReleased(int x, int y, int button) { dragging = null; }

    void scrolled(int dir) {
        if (mouseX >= bodyX && mouseX <= bodyX + bodyW && mouseY >= bodyTop && mouseY <= bodyBottom) {
            scroll = clamp(scroll - dir * 20, 0, maxScroll);
            colorOpen = null;
        }
    }

    @SuppressWarnings("unchecked")
    void keyTyped(char c, int key) {
        if (capturing != null) {
            Setting<Integer> s = (Setting<Integer>) capturingSetting;
            capturing = null;
            if (key == 1) return;                        // Escape: cancel
            s.set(key == 14 || key == 211 ? 0 : key);   // Backspace / Delete: no key
            return;
        }
        if (focused != null) {
            if (key == 1) {                              // Escape: undo the edit
                focused = null;
                focusedSetting = null;
            } else if (key == 28 || key == 156 || key == 15) {
                commitText();
            } else if (key == 14) {
                if (typed.length() > 0) typed.setLength(typed.length() - 1);
            } else if (c >= 32 && c != 127 && typed.length() < 256) {
                typed.append(c);
            }
            return;
        }
        if (key == 1 || (key != 0 && key == model.menuKey())) {
            close();
            return;
        }
        if (key == 200 || key == 208) {                  // Up / Down: previous / next page
            List<MenuModel.Page> pages = model.pages();
            for (int i = 0; i < pages.size(); i++) {
                if (pages.get(i).id().equals(selected)) {
                    int j = Math.max(0, Math.min(pages.size() - 1, i + (key == 200 ? -1 : 1)));
                    select(pages.get(j).id());
                    return;
                }
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    /** Tests: logs where every clickable thing is when the layout changes ({@code -Dprism.menu.debug=true}). */
    private void dumpLayout() {
        StringBuilder sb = new StringBuilder();
        for (Hit h : hits) {
            sb.append(String.format(Locale.ROOT, "%s %d %d %d %d%n", h.id,
                    Math.round(h.x), Math.round(h.y), Math.round(h.w), Math.round(h.h)));
        }
        String layout = sb.toString();
        if (layout.equals(lastLayout)) return;
        lastLayout = layout;
        log.info("menu layout\n" + layout + "menu layout end");
    }
}
