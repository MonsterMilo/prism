package prism.core.menu;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import prism.api.Logger;
import prism.api.settings.ColumnOption;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.settings.SettingType;
import prism.api.settings.Settings;

/**
 * The in-game menu: a sidebar with Prism and every plugin, and the selected page's settings.
 * Changes apply and save at once. Runs on the client thread only (it's driven by the screen).
 */
public final class Menu implements View {
    static final float TITLE = 12f, BODY = 7.5f, SMALL = 6.2f;
    // corner radii (GUI units): window, card, controls and sidebar items
    private static final float R_WIN = 10, R_CARD = 7, R_CTRL = 5;
    /** The current theme's colours; set at the start of every frame. */
    private Theme T = Theme.CLASSIC;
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
    /** Drawer: the page whose settings are open under its row (null: none), and whether the catalog shows. */
    private static String expanded;
    private static boolean drawerCatalog;
    private long openedAt;
    private float scroll, maxScroll;
    /** The sidebar's page list scrolls on its own when there are more pages than fit. */
    private float navScroll, navMax, navX, navW, navTop, navBottom;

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

    /** Shows this page next time the menu draws. */
    void show(String pageId) {
        select(pageId);
        drawerCatalog = MenuModel.CATALOG.equals(pageId);
        if (!drawerCatalog) expanded = pageId;
    }

    void open(Object mc) throws Exception {
        screens.init();
        minecraft = mc;
        openedAt = System.nanoTime();
        lastLayout = "";   // logged again on every open (debug), even if it looks like last time's
        focused = capturing = colorOpen = null;
        dragging = null;
        screens.open(mc);          // the screen it replaces gets its "closed" first
        MenuBridge.attach(this);
        Keys.repeat(true);
    }

    boolean isOpen(Object mc) { return MenuBridge.attached() == this && screens.isOpen(mc); }

    boolean anyScreen(Object mc) { return screens.anyScreen(mc); }

    String currentScreen(Object mc) { return screens.current(mc); }

    void close() {
        commitText();
        try {
            if (minecraft != null) screens.close(minecraft);
        } catch (Exception e) {
            log.error("closing the menu failed", e);
        }
    }

    @Override
    public void closed() {
        Keys.repeat(false);
        commitText();
        dragging = null;
        // these hold plugins' settings (and through them their class loaders): nothing kept once closed
        hits.clear();
        prevChoice.clear();
        sliderX.clear();
        capturing = colorOpen = listOpen = null;
        closeAdd();
        colDrag = null;
        paletteSetting = listSetting = null;
        listPage = null;
        capturingSetting = null;
        focusedSetting = null;
    }

    // ------------------------------------------------------------------ drawing

    private static final class Hit {
        final String id;
        final float x, y, w, h;
        final Runnable click;
        final boolean body;  // inside the scrolling area: only clickable where it's visible
        Setting<?> slider;   // set for sliders (dragging)
        ColDrag column;      // set for columns (dragged into order)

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

    @Override
    public void draw(int mx, int my, int width, int height) {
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
        T = Theme.named(model.theme());
        screenH = H;
        if ("Drawer".equals(model.layout())) {
            drawDrawer(W, H);
            drawPalette();
            drawList();
            drawAddList();
            drawTip(W, H);
            return;
        }
        float opacity = model.opacity();
        Paint.rect(0, 0, W, H, T.dim);
        float ww = clamp(W * 0.8f, 300, 520), wh = clamp(H * (H < 300 ? 0.9f : 0.84f), 190, 320);
        float rise = (1 - Paint.fade) * 6;
        float wx = Math.round((W - ww) / 2), wy = Math.round((H - wh) / 2 + rise);
        float sw = Math.round(clamp(ww * 0.27f, 112, 140));

        if (T.shadow != 0) Paint.shadow(wx, wy, ww, wh, R_WIN, 18, 4, T.shadow);
        if (T.glow != 0) Paint.shadow(wx, wy, ww, wh, R_WIN, 8, Paint.alpha(T.glow, 0.3f));
        Paint.blurBehind(wx, wy, ww, wh, R_WIN);
        Paint.round(wx, wy, ww, wh, R_WIN, Paint.alpha(T.window, opacity));
        Paint.round(wx, wy, sw, wh, R_WIN, 0, 0, R_WIN, Paint.alpha(T.sidebar, opacity));
        Paint.rect(wx + sw, wy, Paint.pixel, wh, T.light ? 0x140F1A2A : 0x14FFFFFF);
        if (T.border != 0) Paint.ring(wx, wy, ww, wh, R_WIN, Math.max(Paint.pixel, 0.5f), T.border);
        if (T.topLine != null) Paint.hGradient(wx + 12, wy, ww - 24, Math.max(Paint.pixel, 0.75f), T.topLine);

        List<MenuModel.Page> pages = model.pages();
        MenuModel.Page page = null;
        for (MenuModel.Page p : pages) if (p.id().equals(selected)) page = p;
        if (page == null && !pages.isEmpty()) {
            page = pages.get(0);
            selected = page.id();
        }

        drawSidebar(pages, wx, wy, sw, wh);
        if (searching()) drawSearchPage(pages, wx + sw + 12, wy + 10, ww - sw - 24, wh - 20);
        else if (page != null) drawPage(page, wx + sw + 12, wy + 10, ww - sw - 24, wh - 20);
        drawPalette();
        drawList();
        drawAddList();
        drawTip(W, H);
    }

    /** A group's name above its pages in the sidebar. */
    private static final float GROUP_H = 18, GAP_H = 7;

    private void drawSidebar(List<MenuModel.Page> pages, float x, float y, float w, float h) {
        Paint.gem(x + 15, y + 19, 11, T.gem != null ? T.gem : new int[] {T.accent, T.accent, T.accent, T.accent});
        Text.draw("Prism", x + 25, y + 10, 9.5f, T.text, true);
        Text.draw("v" + model.version(), x + 25, y + 21, SMALL, T.muted, false);
        searchBox(x + 6, y + 34, w - 12);
        float listTop = y + 52, listBottom = y + h - 20;
        navX = x;
        navW = w;
        navTop = listTop;
        navBottom = listBottom;
        float total = pages.size() * 17 - 1;
        String g = null;
        for (MenuModel.Page p : pages) {
            if (p.group() != null && !p.group().equals(g)) total += GROUP_H;
            else if (p.group() == null && g != null) total += GAP_H;
            g = p.group();
        }
        navMax = Math.max(0, total - (listBottom - listTop));
        navScroll = clamp(navScroll, 0, navMax);
        Paint.clip(x, listTop, w, listBottom - listTop);
        float iy = listTop - navScroll;
        String group = null;
        for (MenuModel.Page p : pages) {
            if (p.group() != null && !p.group().equals(group)) {   // "BUILT-IN", "PLUGINS": a thin line, then the name
                Paint.rect(x + 10, iy + 4, w - 20, Math.max(Paint.pixel, 0.5f), T.light ? 0x1A0F1A2A : 0x14FFFFFF);
                Text.draw(p.group().toUpperCase(Locale.ROOT), x + 10, iy + GROUP_H - Text.height(SMALL) - 3, SMALL, T.section, true);
                iy += GROUP_H;
            } else if (p.group() == null && group != null) {   // back out of a group (Get plugins): a line
                Paint.rect(x + 10, iy + GAP_H / 2 - 0.5f, w - 20, Math.max(Paint.pixel, 0.5f), T.light ? 0x1A0F1A2A : 0x14FFFFFF);
                iy += GAP_H;
            }
            group = p.group();
            if (iy + 16 <= listTop || iy >= listBottom) {   // scrolled out of view
                iy += 17;
                continue;
            }
            boolean sel = p.id().equals(selected) && !searching();
            boolean hov = hover(x + 6, iy, w - 12, 16);
            if (sel) {
                if (T.light && T.shadow != 0) Paint.shadow(x + 6, iy, w - 12, 16, R_CTRL, 3, 0.5f, Paint.alpha(T.shadow, 0.6f));
                if (T.glow != 0) Paint.shadow(x + 6, iy, w - 12, 16, R_CTRL, 4, Paint.alpha(T.glow, 0.35f));
                Paint.round(x + 6, iy, w - 12, 16, R_CTRL, T.navActive);
                if (T.navActiveBorder != 0) Paint.ring(x + 6, iy, w - 12, 16, R_CTRL, Math.max(Paint.pixel, 0.5f), T.navActiveBorder);
            } else if (hov) {
                Paint.round(x + 6, iy, w - 12, 16, R_CTRL, T.navHover);
            }
            int ink = sel ? T.navActiveText : (p.enabled() ? T.navText : T.muted);
            Icons.draw(p, x + 17, iy + 8, sel ? T.navActiveText : Paint.alpha(ink, 0.8f));
            int dot = p.error() != null ? T.bad : !p.enabled() ? T.faint : p.toggleable() ? T.good : 0;   // Prism's own pages: none
            if (dot != 0) Paint.circle(x + w - 14, iy + 8, 1.6f, dot);
            Text.draw(Text.fit(p.title(), w - (dot != 0 ? 46 : 35), BODY, sel), x + 27, iy + (16 - Text.height(BODY)) / 2, BODY, ink, sel);
            String id = p.id();
            if (iy >= listTop && iy + 16 <= listBottom) hit("page:" + id, x + 6, iy, w - 12, 16, () -> {
                clearSearch();
                select(id);
            });
            iy += 17;
        }
        Paint.unclip();
        if (navMax > 0) {   // scroll bar
            float lh = listBottom - listTop, barH = Math.max(12, lh * lh / (lh + navMax));
            Paint.round(x + w - 4, listTop + (lh - barH) * (navScroll / navMax), 2, barH, 1, T.track);
        }
        Text.draw("Esc to close", x + 10, y + h - 14, SMALL, T.faint, false);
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
        Text.draw(Text.fit(page.title(), w - 40, TITLE, true), x, y, TITLE, T.text, true);
        float sub = y + Text.height(TITLE) + 1;
        String subtitle = page.subtitle() == null ? "" : page.subtitle();
        if (!subtitle.isEmpty()) Text.draw(Text.fit(subtitle, w, SMALL + 0.6f, false), x, sub, SMALL + 0.6f, T.muted, false);
        if (page.toggleable()) {
            boolean on = page.enabled();
            float sx = x + w - 20, sy = y + 3;
            drawSwitch(sx, sy, on);
            hit("toggle:" + page.id(), sx - 2, sy - 2, 22, 14, () -> page.setEnabled(!on));
        }
        List<MenuModel.SourceRow> sourceRows = page.sources();
        if (sourceRows != null && !sourceRows.isEmpty()) smallButton(page.id() + "/test", "Test all", x + w, y + 2, true, () -> page.testKey(null));
        if (resettable(page)) resetButton(page, x + w - (page.toggleable() ? 26 : 0), y + 2, true);
        float top = sub + Text.height(SMALL) + 8;
        float footer = 18;
        float bodyH = h - (top - y) - footer;

        // footer
        Text.draw("Saves instantly", x, y + h - 11, SMALL, T.faint, false);
        float dw = 34, dx = x + w - dw, dy = y + h - 14;
        boolean dh = hover(dx, dy, dw, 13);
        if (T.glow != 0) Paint.shadow(dx, dy, dw, 13, R_CTRL, 5, Paint.alpha(T.glow, 0.45f));
        Paint.round(dx, dy, dw, 13, R_CTRL, dh ? T.accentHover : T.accent);
        Text.draw("Done", dx + (dw - Text.width("Done", BODY, true)) / 2, dy + (13 - Text.height(BODY)) / 2, BODY, T.accentText, true);
        hit("done", dx, dy, dw, 13, this::close);

        // body
        List<MenuModel.Card> cards = page.cards();
        if (cards != null) {
            drawCards(page, cards, x, top, w, bodyH);
            return;
        }
        if (sourceRows != null) {
            drawSources(page, sourceRows, x, top, w, bodyH);
            return;
        }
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
            List<String> descLines = lines(desc, w - 16);
            float headH = 12 + descLines.size() * 8 + (descLines.isEmpty() ? 0 : 3);   // room between the description and a lit row
            float cardH = headH + 4;
            List<String> cols = sec.columns();
            String foldId = page.id() + "/" + sec.key() + ":fold";
            boolean shut = sec.folded() && !unfolded.contains(foldId);
            if (shut) cardH = headH + 8;
            else cardH += bodyHeight(sec, items, w);
            if (T.light && T.shadow != 0) Paint.shadow(x, cy, w, cardH, R_CARD, 4, 1, Paint.alpha(T.shadow, 0.35f));
            Paint.round(x, cy, w, cardH, R_CARD, T.card);
            if (T.cardBorder != 0) Paint.ring(x, cy, w, cardH, R_CARD, Math.max(Paint.pixel, 0.5f), T.cardBorder);
            Text.draw(sec.label().toUpperCase(Locale.ROOT), x + 8, cy + 6.5f, SMALL, T.section, true);
            for (int i = 0; i < descLines.size(); i++) Text.draw(descLines.get(i), x + 8, cy + 15 + i * 8, SMALL, T.muted, false);
            if (sec.folded()) foldButton(foldId, !shut, x + w - 8, cy + 5, cy + 14 > top && cy < top + bodyH);
            float ry = cy + headH + 2;
            if (shut) {
                cy += cardH + 6;
                continue;
            }
            drawBody(page, sec, items, x, ry, w, top, bodyH);
            cy += cardH + 6;
        }
        Paint.unclip();
        inBody = false;
        maxScroll = Math.max(0, (cy + scroll) - top - 6 - bodyH);
        scroll = clamp(scroll, 0, maxScroll);
        if (maxScroll > 0) {   // scroll bar
            float barH = Math.max(14, bodyH * bodyH / (bodyH + maxScroll));
            float barY = top + (bodyH - barH) * (scroll / maxScroll);
            Paint.round(x + w + 3, barY, 2, barH, 1, T.light ? 0x40000000 : 0x66FFFFFF);
        }
        bodyTop = top;
        bodyBottom = top + bodyH;
        bodyX = x;
        bodyW = w;
    }

    private float bodyTop, bodyBottom, bodyX, bodyW;

    /** Folded sections the player opened ("page/section:fold"), kept between opens. */
    private static final java.util.Set<String> unfolded = new java.util.HashSet<>();

    /** Show / Hide for a folded section, right-aligned at {@code right}. */
    private void foldButton(String id, boolean open, float right, float y, boolean clickable) {
        String label = open ? "Hide" : "Show";
        float bw = Text.width(label, SMALL, true) + 10, bh = 10, bx = right - bw;
        control(bx, y, bw, bh, hover(bx, y, bw, bh) ? T.ctrlHover : T.ctrl);
        Text.draw(label, bx + 5, y + (bh - Text.height(SMALL)) / 2, SMALL, T.text, true);
        if (clickable) hit(id, bx, y, bw, bh, () -> {
            if (!unfolded.remove(id)) unfolded.add(id);
        });
    }

    // ------------------------------------------------------------------ drawer layout

    /**
     * The drawer: a full-height panel on the right, the game still visible beside it. Every page is a
     * row (name, switch); clicking one opens its settings under it. Get plugins is in the footer.
     */
    private void drawDrawer(int W, int H) {
        float opacity = model.opacity();
        float pw = Math.round(clamp(W * 0.36f, 210, 300));
        float slide = (1 - Paint.fade) * 24;
        float px = W - pw + slide, ph = H;
        Paint.rect(0, 0, W - pw, H, Paint.alpha(T.dim, 0.5f));
        if (T.shadow != 0) Paint.shadow(px, 0, pw + 20, ph, 0, 18, T.shadow);
        Paint.blurBehind(px, 0, pw, ph, 0);
        Paint.rect(px, 0, pw, ph, Paint.alpha(T.window, opacity));
        Paint.rect(px, 0, Math.max(Paint.pixel, 0.5f), ph, T.border != 0 ? T.border : (T.light ? 0x140F1A2A : 0x14FFFFFF));
        if (T.topLine != null) Paint.hGradient(px + 12, 0, pw - 24, Math.max(Paint.pixel, 0.75f), T.topLine);

        // header: gem, name and version, close
        float x = px + 12, w = pw - 24;
        Paint.gem(x + 5, 17, 11, T.gem != null ? T.gem : new int[] {T.accent, T.accent, T.accent, T.accent});
        Text.draw("Prism", x + 15, 8, 9.5f, T.text, true);
        Text.draw("v" + model.version(), x + 15, 19, SMALL, T.muted, false);
        float cx = x + w - 14, cyy = 9;
        boolean ch = hover(cx, cyy, 14, 14);
        control(cx, cyy, 14, 14, ch ? T.ctrlHover : T.ctrl);
        Text.draw("\u00D7", cx + (14 - Text.width("\u00D7", BODY, true)) / 2, cyy + (14 - Text.height(BODY)) / 2, BODY, T.muted, true);
        hit("close", cx, cyy, 14, 14, this::close);

        float top = 34, footer = 26;
        if (!drawerCatalog) {
            searchBox(x, top, w);
            top += 18;
        }
        float bodyH = ph - top - footer;
        // footer: Get plugins (or Back from it) and Done
        float fy = ph - footer + 6, half = (w - 6) / 2;
        String left = drawerCatalog ? "Back" : "Get plugins";
        boolean lh = hover(x, fy, half, 14);
        control(x, fy, half, 14, lh ? T.ctrlHover : T.ctrl);
        Text.draw(left, x + (half - Text.width(left, BODY, true)) / 2, fy + (14 - Text.height(BODY)) / 2, BODY, T.text, true);
        hit("drawer:catalog", x, fy, half, 14, () -> {
            commitText();
            drawerCatalog = !drawerCatalog;
            scroll = 0;
            colorOpen = capturing = null;
        });
        float dx = x + half + 6;
        boolean dh = hover(dx, fy, half, 14);
        if (T.glow != 0) Paint.shadow(dx, fy, half, 14, R_CTRL, 5, Paint.alpha(T.glow, 0.45f));
        Paint.round(dx, fy, half, 14, R_CTRL, dh ? T.accentHover : T.accent);
        Text.draw("Done", dx + (half - Text.width("Done", BODY, true)) / 2, fy + (14 - Text.height(BODY)) / 2, BODY, T.accentText, true);
        hit("done", dx, fy, half, 14, this::close);

        List<MenuModel.Page> pages = model.pages();
        if (drawerCatalog) {
            for (MenuModel.Page p : pages) {
                if (!MenuModel.CATALOG.equals(p.id())) continue;
                Text.draw(p.title(), x, top - 2, BODY, T.text, true);
                List<MenuModel.Card> cards = p.cards();
                drawCards(p, cards == null ? new ArrayList<>() : cards, x, top + Text.height(BODY) + 4, w, bodyH - Text.height(BODY) - 4);
            }
            return;
        }

        if (searching()) {
            drawResults(pages, x, top, w, bodyH, false);
            return;
        }
        Paint.clip(px, top, pw, bodyH);
        inBody = true;
        float y = top - scroll;
        String group = null;
        for (MenuModel.Page p : pages) {
            if (MenuModel.CATALOG.equals(p.id())) continue;
            if (p.group() != null && !p.group().equals(group)) {
                if (y + GROUP_H > top && y < top + bodyH) {
                    Text.draw(p.group().toUpperCase(Locale.ROOT), x + 4, y + GROUP_H - Text.height(SMALL) - 3, SMALL, T.section, true);
                }
                y += GROUP_H;
            }
            group = p.group();
            y = drawDrawerRow(p, x, y, w, top, bodyH) + 3;
        }
        Paint.unclip();
        inBody = false;
        maxScroll = Math.max(0, (y + scroll) - top - bodyH);
        scroll = clamp(scroll, 0, maxScroll);
        if (maxScroll > 0) {
            float barH = Math.max(14, bodyH * bodyH / (bodyH + maxScroll));
            float barY = top + (bodyH - barH) * (scroll / maxScroll);
            Paint.round(px + pw - 4, barY, 2, barH, 1, T.light ? 0x40000000 : 0x66FFFFFF);
        }
        bodyTop = top;
        bodyBottom = top + bodyH;
        bodyX = px;
        bodyW = pw;
    }

    /** One page in the drawer: its row, and its settings under it when open. Returns the bottom. */
    private float drawDrawerRow(MenuModel.Page p, float x, float y, float w, float clipTop, float clipH) {
        boolean open = p.id().equals(expanded);
        float rowH = 18;
        float contentH = open ? drawerContent(p, x, y + rowH, w, clipTop, clipH, false) : 0;
        float h = rowH + contentH;
        boolean visibleRow = y + rowH > clipTop && y < clipTop + clipH;
        boolean hov = hover(x, y, w, rowH) && mouseY >= clipTop && mouseY < clipTop + clipH;
        if (open) {
            if (T.light && T.shadow != 0) Paint.shadow(x, y, w, h, R_CARD, 4, 1, Paint.alpha(T.shadow, 0.35f));
            Paint.round(x, y, w, h, R_CARD, T.card);
            if (T.cardBorder != 0) Paint.ring(x, y, w, h, R_CARD, Math.max(Paint.pixel, 0.5f), T.cardBorder);
        } else if (hov) {
            Paint.round(x, y, w, rowH, R_CTRL, T.rowHover);
        }
        int ink = p.enabled() ? T.text : T.muted;
        Icons.draw(p, x + 10, y + rowH / 2, Paint.alpha(ink, 0.8f));
        if (p.error() != null) Paint.circle(x + 16, y + rowH / 2 - 4, 1.6f, T.bad);
        float nameW = w - 60;
        Text.draw(Text.fit(p.title(), nameW, BODY, true), x + 20, y + (rowH - Text.height(BODY)) / 2, BODY, ink, true);
        // chevron: open / closed
        String chev = open ? "-" : "+";
        Text.draw(chev, x + w - 9 - Text.width(chev, BODY, true) / 2, y + (rowH - Text.height(BODY)) / 2, BODY, T.muted, true);
        String id = p.id();
        if (visibleRow) hit("page:" + id, x, y, w, rowH, () -> {
            commitText();
            expanded = id.equals(expanded) ? null : id;
            selected = id;
            capturing = colorOpen = null;
        });
        if (p.toggleable()) {
            boolean on = p.enabled();
            float sx = x + w - 40, sy = y + (rowH - 10) / 2;
            drawSwitch(sx, sy, on);
            if (visibleRow) hit("toggle:" + id, sx - 2, sy - 2, 22, 14, () -> p.setEnabled(!on));
        }
        if (open) drawerContent(p, x, y + rowH, w, clipTop, clipH, true);
        return y + h;
    }

    /** An open page's settings in the drawer (or why there are none). Measures only unless `draw`. */
    private float drawerContent(MenuModel.Page p, float x, float y, float w, float clipTop, float clipH, boolean draw) {
        List<MenuModel.SourceRow> rows = p.sources();
        if (rows != null) {
            float cy = y;
            if (rows.isEmpty()) {
                if (draw) Text.draw(Text.fit(NO_SOURCES, w - 16, SMALL, false), x + 8, cy + 1, SMALL, T.muted, false);
                return Text.height(SMALL) + 7;
            }
            for (MenuModel.SourceRow r : rows) cy += sourceRow(p, p.id() + "/" + r.id, r, x, cy, w, clipTop, clipH, draw, 0);
            if (draw) smallButton(p.id() + "/test", "Test all", x + w - 8, cy + 1, cy + 14 > clipTop && cy < clipTop + clipH, () -> p.testKey(null));
            return cy - y + 19;
        }
        String msg = null;
        Settings settings = p.settings();
        if (p.error() != null) msg = "\u00A7c" + p.error();
        else if (!p.enabled() || settings == null) msg = p.title() + " is off. Turn it on to change its settings.";
        else if (settings.sections().isEmpty()) msg = "No settings.";
        if (msg != null) {
            if (draw) Text.draw(Text.fit(msg, w - 16, SMALL, false), x + 8, y + 1, SMALL, T.muted, false);
            return Text.height(SMALL) + 7;
        }
        float cy = y;
        String sub = p.subtitle() == null ? "" : p.subtitle();
        if (!sub.isEmpty()) {
            if (draw) Text.draw(Text.fit(sub, w - 16, SMALL, false), x + 8, cy, SMALL, T.muted, false);
            cy += Text.height(SMALL) + 3;
        }
        for (Section sec : settings.sections()) {
            List<Setting<?>> items = new ArrayList<>();
            for (Setting<?> s : settings.all()) if (s.key().startsWith(sec.key() + ".")) items.add(s);
            if (items.isEmpty()) continue;
            if (draw) Text.draw(sec.label().toUpperCase(Locale.ROOT), x + 8, cy + 3, SMALL, T.section, true);
            String foldId = p.id() + "/" + sec.key() + ":fold";
            boolean shut = sec.folded() && !unfolded.contains(foldId);
            if (draw && sec.folded()) foldButton(foldId, !shut, x + w - 8, cy + 1, cy + 12 > clipTop && cy < clipTop + clipH);
            cy += 11;
            if (shut) {
                cy += 3;
                continue;
            }
            List<String> descLines = lines(sec.description(), w - 16);
            for (String line : descLines) {
                if (draw) Text.draw(line, x + 8, cy, SMALL, T.muted, false);
                cy += 8;
            }
            if (!descLines.isEmpty()) cy += 3;
            if (draw) drawBody(p, sec, items, x, cy, w, clipTop, clipH);
            cy += bodyHeight(sec, items, w);
        }
        if (draw) resetButton(p, x + w - 8, cy + 1, cy + 14 > clipTop && cy < clipTop + clipH);
        return cy - y + 19;
    }

    private String resetArmed;
    private long resetAt;

    /** A page of settings (not the catalog, Sources and keys, or a plugin that's off or broken). */
    private static boolean resettable(MenuModel.Page p) {
        return p.cards() == null && p.sources() == null && p.error() == null && p.enabled() && p.settings() != null
                && !p.settings().sections().isEmpty();
    }

    /** Reset: the first click asks "Sure?", the second (within 3 s) puts the page's settings back to their defaults. */
    private void resetButton(MenuModel.Page p, float right, float y, boolean clickable) {
        String id = p.id() + "/reset";
        boolean armed = id.equals(resetArmed) && System.currentTimeMillis() - resetAt < 3000;
        smallButton(id, armed ? "Sure?" : "Reset", right, y, clickable, () -> {
            if (id.equals(resetArmed) && System.currentTimeMillis() - resetAt < 3000) {
                resetArmed = null;
                commitText();
                p.reset();
            } else {
                resetArmed = id;
                resetAt = System.currentTimeMillis();
            }
        });
    }

    /** A page of cards (the plugin catalog): title, subtitle and text on the left, a button on the right. */
    private void drawCards(MenuModel.Page page, List<MenuModel.Card> cards, float x, float top, float w, float bodyH) {
        String note = page.note();
        float start = top;
        if (note != null) {
            message(note, x, top - 4, w);
            start += Text.height(BODY) + 4;
            bodyH -= Text.height(BODY) + 4;
        }
        Paint.clip(x - 2, start, w + 4, bodyH);
        inBody = true;
        float cy = start - scroll;
        for (MenuModel.Card c : cards) {
            float ch = 37 + (c.error != null ? 8 : 0);
            if (cy + ch < start || cy > start + bodyH) {   // out of view: only its height counts
                cy += ch + 6;
                continue;
            }
            if (T.light && T.shadow != 0) Paint.shadow(x, cy, w, ch, R_CARD, 4, 1, Paint.alpha(T.shadow, 0.35f));
            Paint.round(x, cy, w, ch, R_CARD, T.card);
            if (T.cardBorder != 0) Paint.ring(x, cy, w, ch, R_CARD, Math.max(Paint.pixel, 0.5f), T.cardBorder);
            float bw = Text.width(c.button, BODY, true) + 14, bx = x + w - 8 - bw, by = cy + (ch - 13) / 2;
            float textW = bx - x - 16;
            Text.draw(Text.fit(c.title, textW, BODY, true), x + 8, cy + 5, BODY, T.text, true);
            Text.draw(Text.fit(c.subtitle, textW, SMALL, false), x + 8, cy + 6 + Text.height(BODY), SMALL, T.muted, false);
            Text.draw(Text.fit(c.text, textW, SMALL, false), x + 8, cy + 7 + Text.height(BODY) + Text.height(SMALL), SMALL, T.muted, false);
            if (c.error != null) {
                Text.draw(Text.fit(c.error, textW, SMALL, false), x + 8, cy + 8 + Text.height(BODY) + 2 * Text.height(SMALL), SMALL, T.bad, false);
            }
            boolean visible = by + 13 > start && by < start + bodyH;
            if (c.press != null) {
                boolean bh = hover(bx, by, bw, 13) && mouseY >= start && mouseY < start + bodyH;
                if (T.glow != 0) Paint.shadow(bx, by, bw, 13, R_CTRL, 5, Paint.alpha(T.glow, 0.45f));
                Paint.round(bx, by, bw, 13, R_CTRL, bh ? T.accentHover : T.accent);
                Text.draw(c.button, bx + 7, by + (13 - Text.height(BODY)) / 2, BODY, T.accentText, true);
                if (visible) hit("card:" + c.id, bx, by, bw, 13, c.press);
            } else {
                control(bx, by, bw, 13, T.ctrl);
                Text.draw(c.button, bx + 7, by + (13 - Text.height(BODY)) / 2, BODY, T.muted, true);
            }
            cy += ch + 6;
        }
        Paint.unclip();
        inBody = false;
        maxScroll = Math.max(0, (cy + scroll) - start - 6 - bodyH);
        scroll = clamp(scroll, 0, maxScroll);
        if (maxScroll > 0) {
            float barH = Math.max(14, bodyH * bodyH / (bodyH + maxScroll));
            float barY = start + (bodyH - barH) * (scroll / maxScroll);
            Paint.round(x + w + 3, barY, 2, barH, 1, T.light ? 0x40000000 : 0x66FFFFFF);
        }
        bodyTop = start;
        bodyBottom = start + bodyH;
        bodyX = x;
        bodyW = w;
    }

    // ------------------------------------------------------------------ settings search

    /** What's typed in the search box; results show while it isn't empty. */
    private final StringBuilder search = new StringBuilder();
    private boolean searchFocused;
    private static final String SEARCH_ID = "search";

    private boolean searching() { return search.toString().trim().length() > 0; }

    private void clearSearch() {
        if (search.length() > 0) scroll = 0;
        search.setLength(0);
        searchFocused = false;
    }

    private void searchBox(float x, float y, float w) {
        float h = 13;
        boolean hov = hover(x, y, w, h);
        Paint.round(x, y, w, h, R_CTRL, hov && !searchFocused ? T.ctrlHover : T.ctrl);
        int edge = searchFocused ? T.accent : T.ctrlBorder != 0 ? T.ctrlBorder : T.track;
        Paint.ring(x, y, w, h, R_CTRL, searchFocused ? 0.75f : Math.max(Paint.pixel, 0.5f), edge);
        // a small magnifying glass
        float gx = x + 7, gy = y + h / 2 - 0.5f;
        Paint.ring(gx - 2.4f, gy - 2.4f, 4.8f, 4.8f, 2.4f, 0.8f, T.muted);
        Paint.round(gx + 1.6f, gy + 1.7f, 2.2f, 0.9f, 0.45f, T.muted);
        String text = search.toString();
        float tx = x + 13;
        if (text.isEmpty()) {
            Text.draw(Text.fit(searchFocused ? "Type to search" : "Search settings", w - 18, SMALL + 0.6f, false), tx, y + (h - Text.height(SMALL + 0.6f)) / 2,
                    SMALL + 0.6f, T.faint, false);
        } else {
            float tw = Text.draw(Text.tail(text, w - 30, SMALL + 0.6f, false), tx, y + (h - Text.height(SMALL + 0.6f)) / 2, SMALL + 0.6f, T.text, false);
            if (searchFocused && (System.nanoTime() / 500_000_000L) % 2 == 0) Paint.rect(tx + tw + 0.5f, y + 3, Math.max(Paint.pixel, 0.6f), 7, T.text);
            // clear
            float cx = x + w - 11;
            Text.draw("\u00D7", cx + (9 - Text.width("\u00D7", BODY, true)) / 2, y + (h - Text.height(BODY)) / 2, BODY, T.muted, true);
            hit(SEARCH_ID + ":clear", cx, y, 9, h, this::clearSearch);
        }
        hit(SEARCH_ID, x, y, w - (text.isEmpty() ? 0 : 12), h, () -> {
            commitText();
            searchFocused = true;
        });
    }

    /** True when every word of the search is in one of `texts`. */
    private boolean matches(String... texts) {
        StringBuilder all = new StringBuilder();
        for (String t : texts) if (t != null) all.append(' ').append(t.toLowerCase(Locale.ROOT));
        String hay = all.toString();
        for (String word : search.toString().toLowerCase(Locale.ROOT).trim().split("\\s+")) {
            if (!word.isEmpty() && !hay.contains(word)) return false;
        }
        return true;
    }

    /** One group of results: a page's section (its matching settings), or pages and sources to open. */
    private static final class Group {
        final MenuModel.Page page;
        final String id, title;
        final Section section;   // null: a "go to" row
        final List<Setting<?>> items;

        Group(MenuModel.Page page, String id, String title, Section section, List<Setting<?>> items) {
            this.page = page;
            this.id = id;
            this.title = title;
            this.section = section;
            this.items = items;
        }
    }

    private List<Group> results(List<MenuModel.Page> pages) {
        List<Group> out = new ArrayList<>();
        List<Group> jumps = new ArrayList<>();
        for (MenuModel.Page p : pages) {
            if (matches(p.title(), p.subtitle())) jumps.add(new Group(p, "result:" + p.id(), p.title(), null, null));
            List<MenuModel.SourceRow> rows = p.sources();
            if (rows != null) {
                for (MenuModel.SourceRow r : rows) {
                    if (matches(p.title(), r.label, r.what, r.host)) jumps.add(new Group(p, "result:" + p.id() + ":" + r.id, p.title() + "  \u00B7  " + r.label, null, null));
                }
            }
            Settings settings = p.settings();
            if (settings == null || !p.enabled() || p.error() != null) continue;
            for (Section sec : settings.sections()) {
                List<Setting<?>> all = new ArrayList<>(), hit = new ArrayList<>();
                for (Setting<?> st : settings.all()) if (st.key().startsWith(sec.key() + ".")) all.add(st);
                boolean grid = !sec.columns().isEmpty();
                for (Setting<?> st : all) {
                    if (matches(p.title(), sec.label(), st.label(), st.description())) hit.add(st);
                }
                if (grid && (!hit.isEmpty() || matches(p.title(), sec.label()))) hit = all;   // a table shows whole
                if (!hit.isEmpty()) out.add(new Group(p, null, p.title() + "  \u00B7  " + sec.label(), sec, hit));
            }
        }
        out.addAll(0, jumps.size() > 6 ? jumps.subList(0, 6) : jumps);
        return out;
    }

    /** The sidebar layout's results: a title, then the results. */
    private void drawSearchPage(List<MenuModel.Page> pages, float x, float y, float w, float h) {
        Text.draw("Search", x, y, TITLE, T.text, true);
        float sub = y + Text.height(TITLE) + 1;
        Text.draw(Text.fit("Settings matching \u201C" + search.toString().trim() + "\u201D", w - 40, SMALL + 0.6f, false), x, sub, SMALL + 0.6f, T.muted, false);
        float top = sub + Text.height(SMALL) + 8;
        drawResults(pages, x, top, w, h - (top - y) - 4, true);
    }

    private void drawResults(List<MenuModel.Page> pages, float x, float top, float w, float bodyH, boolean boxed) {
        List<Group> groups = results(pages);
        if (groups.isEmpty()) {
            Text.draw(Text.fit("Nothing matches \u201C" + search.toString().trim() + "\u201D.", w - 8, BODY, false), x + (boxed ? 0 : 8), top + 4, BODY, T.muted, false);
            bodyTop = top;
            bodyBottom = top + bodyH;
            bodyX = x;
            bodyW = w;
            maxScroll = 0;
            return;
        }
        Paint.clip(x - 2, top, w + 4, bodyH);
        inBody = true;
        float cy = top - scroll;
        boolean jumping = true;
        for (Group g : groups) {
            if (g.section == null) {   // a page or source to open
                float rh = 17;
                if (cy + rh > top && cy < top + bodyH) {
                    boolean hov = hover(x + 3, cy, w - 6, rh) && mouseY >= top && mouseY < top + bodyH;
                    if (hov) Paint.round(x + 3, cy, w - 6, rh, R_CTRL, T.rowHover);
                    Text.draw(Text.fit(g.title, w - 60, BODY, false), x + 8, cy + (rh - Text.height(BODY)) / 2, BODY, T.text, false);
                    String go = "Open";
                    Text.draw(go, x + w - 8 - Text.width(go, SMALL + 0.6f, true), cy + (rh - Text.height(SMALL + 0.6f)) / 2, SMALL + 0.6f, T.accent, true);
                    String id = g.page.id();
                    hit(g.id, x + 3, cy, w - 6, rh, () -> openFromSearch(id));
                }
                cy += rh;
                continue;
            }
            if (jumping) {
                jumping = false;
                if (cy > top - scroll) cy += 4;
            }
            float headH = 12;
            float listH = bodyHeight(g.section, g.items, w);
            float cardH = headH + 4 + listH;
            if (cy + cardH > top && cy < top + bodyH) {
                if (boxed) {
                    if (T.light && T.shadow != 0) Paint.shadow(x, cy, w, cardH, R_CARD, 4, 1, Paint.alpha(T.shadow, 0.35f));
                    Paint.round(x, cy, w, cardH, R_CARD, T.card);
                    if (T.cardBorder != 0) Paint.ring(x, cy, w, cardH, R_CARD, Math.max(Paint.pixel, 0.5f), T.cardBorder);
                }
                Text.draw(Text.fit(g.title.toUpperCase(Locale.ROOT), w - 16, SMALL, true), x + 8, cy + 6.5f, SMALL, T.section, true);
                float ry = cy + headH + 2;
                drawBody(g.page, g.section, g.items, x, ry, w, top, bodyH);
            }
            cy += cardH + (boxed ? 6 : 2);
        }
        Paint.unclip();
        inBody = false;
        maxScroll = Math.max(0, (cy + scroll) - top - 6 - bodyH);
        scroll = clamp(scroll, 0, maxScroll);
        if (maxScroll > 0) {
            float barH = Math.max(14, bodyH * bodyH / (bodyH + maxScroll));
            float barY = top + (bodyH - barH) * (scroll / maxScroll);
            Paint.round(x + w + 3, barY, 2, barH, 1, T.light ? 0x40000000 : 0x66FFFFFF);
        }
        bodyTop = top;
        bodyBottom = top + bodyH;
        bodyX = x;
        bodyW = w;
    }

    private void openFromSearch(String pageId) {
        clearSearch();
        if ("Drawer".equals(model.layout())) {
            if (MenuModel.CATALOG.equals(pageId)) drawerCatalog = true;
            else expanded = pageId;
            selected = pageId;
            scroll = 0;
        } else {
            select(pageId);
        }
    }

    // ------------------------------------------------------------------ sources and keys

    private static final String NO_SOURCES = "No plugin uses a web source yet.";
    /** "source:<id>" while a key is being typed or pasted into it (focused holds the field's id). */
    private String focusedSource;

    /** The Sources and keys page: a card per source (name, what it's for, its key and the last test). */
    private void drawSources(MenuModel.Page page, List<MenuModel.SourceRow> rows, float x, float top, float w, float bodyH) {
        if (rows.isEmpty()) {
            message(NO_SOURCES, x, top, w);
            return;
        }
        Paint.clip(x - 2, top, w + 4, bodyH);
        inBody = true;
        float cy = top - scroll;
        for (MenuModel.SourceRow r : rows) cy += sourceRow(page, page.id() + "/" + r.id, r, x, cy, w, top, bodyH, true, 1) + 6;
        Paint.unclip();
        inBody = false;
        maxScroll = Math.max(0, (cy + scroll) - top - 6 - bodyH);
        scroll = clamp(scroll, 0, maxScroll);
        if (maxScroll > 0) {
            float barH = Math.max(14, bodyH * bodyH / (bodyH + maxScroll));
            float barY = top + (bodyH - barH) * (scroll / maxScroll);
            Paint.round(x + w + 3, barY, 2, barH, 1, T.light ? 0x40000000 : 0x66FFFFFF);
        }
        bodyTop = top;
        bodyBottom = top + bodyH;
        bodyX = x;
        bodyW = w;
    }

    private static float sourceHeight(MenuModel.SourceRow r) {
        return 7 + Text.height(BODY) + 1 + Text.height(SMALL) + (r.needsKey ? 4 + 13 : 0) + 7;
    }

    /**
     * One source: flat with a line above (drawer, style 0), in a card (Sources and keys, 1) or plain
     * (a plugin's settings, 2). `page` is Sources and keys (it saves keys and switches); `id` starts
     * the row's hit ids. Returns its height; draws only if `draw`.
     */
    private float sourceRow(MenuModel.Page page, String id, MenuModel.SourceRow r, float x, float y, float w, float clipTop, float clipH,
                            boolean draw, int style) {
        float h = sourceHeight(r);
        if (!draw || y + h < clipTop || y > clipTop + clipH) return h;
        boolean visible = true;
        if (style == 2) {
            if (hover(x + 3, y, w - 6, h) && mouseY >= clipTop && mouseY < clipTop + clipH) Paint.round(x + 3, y, w - 6, h, R_CTRL, T.rowHover);
        } else if (style == 1) {
            if (T.light && T.shadow != 0) Paint.shadow(x, y, w, h, R_CARD, 4, 1, Paint.alpha(T.shadow, 0.35f));
            Paint.round(x, y, w, h, R_CARD, T.card);
            if (T.cardBorder != 0) Paint.ring(x, y, w, h, R_CARD, Math.max(Paint.pixel, 0.5f), T.cardBorder);
        } else {
            Paint.rect(x + 8, y, w - 16, Math.max(Paint.pixel, 0.5f), T.light ? 0x14000000 : 0x14FFFFFF);
        }
        float ty = y + 7;
        // name, then the last test as a dot and a word
        float nw = Text.draw(Text.fit(r.label, w * 0.45f, BODY, true), x + 8, ty, BODY, r.enabled ? T.text : T.muted, true);
        String status = !r.enabled ? "Off" : r.needsKey && !r.hasKey ? "No key" : r.status;
        if (!status.isEmpty()) {
            int dot = !r.enabled ? T.faint : Boolean.TRUE.equals(r.ok) ? T.good : Boolean.FALSE.equals(r.ok) ? T.bad : T.faint;
            float sx = x + 8 + nw + 6;
            Paint.circle(sx + 1.5f, ty + Text.height(BODY) / 2, 1.6f, dot);
            Text.draw(Text.fit(status, w - (sx - x) - 40, SMALL, false), sx + 5, ty + (Text.height(BODY) - Text.height(SMALL)) / 2 + 0.5f,
                    SMALL, Boolean.FALSE.equals(r.ok) && r.enabled ? T.bad : T.muted, false);
        }
        boolean on = r.enabled;
        String sid = r.id;
        if (style != 2) {
            float swx = x + w - 26, swy = ty + (Text.height(BODY) - 10) / 2;
            drawSwitch(swx, swy, on);
            if (visible) hit(id + ".on", swx - 2, swy - 2, 22, 14, () -> page.setSource(sid, !on));
        } else if (!on) {   // a plugin's page has one switch per feature: the source's own is on Sources and keys
            smallButton(id + ".on", "Turn on", x + w - 8, ty + (Text.height(BODY) - 13) / 2, visible, () -> page.setSource(sid, true));
        }
        ty += Text.height(BODY) + 1;
        // on a plugin's own page, what that plugin uses it for; on Sources and keys, every use
        String what = r.whats.containsKey(page.title()) ? r.whats.get(page.title()) : r.what;
        float lw = Text.draw(Text.fit(what, w - 16, SMALL, false), x + 8, ty, SMALL, T.muted, false);
        if (!r.users.isEmpty()) {
            float ux = x + 8 + (what.isEmpty() ? 0 : lw + 6);
            Text.draw(Text.fit("Used by " + r.users, x + w - 8 - ux, SMALL, false), ux, ty, SMALL, T.faint, false);
        }
        ty += Text.height(SMALL) + 4;
        if (!r.needsKey) return h;
        // the key: never shown, only whether one is set; typing or Ctrl+V replaces it
        String fieldId = id + ".key";
        boolean editing = fieldId.equals(focused);
        float bw = r.canTest && r.hasKey ? Text.width("Test", BODY, true) + 14 : 0;
        float fx = x + 8, fw = w - 16 - (bw > 0 ? bw + 5 : 0), fh = 13;
        Paint.round(fx, ty, fw, fh, R_CTRL, T.ctrl);
        int edge = editing ? T.accent : T.ctrlBorder != 0 ? T.ctrlBorder : T.track;
        Paint.ring(fx, ty, fw, fh, R_CTRL, editing ? 0.75f : Math.max(Paint.pixel, 0.5f), edge);
        String shown;
        int color = T.text;
        if (editing && typed.length() > 0) {
            StringBuilder dots = new StringBuilder();
            for (int i = 0; i < Math.min(typed.length(), 40); i++) dots.append('\u2022');
            shown = dots.toString();
        } else {
            boolean clear = r.host.startsWith("http://");   // this API has no https: say so where the key goes in
            shown = editing ? "Paste your key (Ctrl+V), then Enter" : r.hasKey ? (clear ? "Key saved (sent unencrypted)" : "Key saved")
                    : clear ? "Click and paste your key (sent unencrypted)" : "Click and paste your key";
            color = T.faint;
        }
        float tw = Text.draw(Text.fit(shown, fw - 10, BODY, false), fx + 5, ty + (fh - Text.height(BODY)) / 2, BODY, color, false);
        if (editing && typed.length() > 0 && (System.nanoTime() / 500_000_000L) % 2 == 0) {
            Paint.rect(fx + 5 + tw + 0.5f, ty + 2.5f, Math.max(Paint.pixel, 0.6f), 8, T.text);
        }
        if (visible) hit(fieldId, fx, ty, fw, fh, () -> {
            if (!fieldId.equals(focused)) {
                commitText();
                focused = fieldId;
                focusedSetting = null;
                focusedSource = sid;
                focusedPage = page;
                typed.setLength(0);
            }
        });
        if (bw > 0) smallButton(id + ".test", "Test", x + w - 8, ty, visible, () -> page.testKey(sid));
        return h;
    }

    private MenuModel.Page focusedPage;

    /** A small button whose right edge is at `right`. */
    private void smallButton(String id, String label, float right, float y, boolean clickable, Runnable press) {
        float bw = Text.width(label, BODY, true) + 14, bx = right - bw;
        boolean bh = hover(bx, y, bw, 13);
        control(bx, y, bw, 13, bh ? T.ctrlHover : T.ctrl);
        Text.draw(label, bx + 7, y + (13 - Text.height(BODY)) / 2, BODY, T.text, true);
        if (clickable) hit(id, bx, y, bw, 13, press);
    }

    /** Text from the clipboard ("" if none or it can't be read). */
    private static String clipboard() {
        try {
            Object o = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().getData(java.awt.datatransfer.DataFlavor.stringFlavor);
            return o == null ? "" : o.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean ctrlDown() {
        try {
            return org.lwjgl.input.Keyboard.isKeyDown(29) || org.lwjgl.input.Keyboard.isKeyDown(157);
        } catch (Throwable t) {
            return false;
        }
    }

    private void message(String text, float x, float y, float w) {
        Text.draw(Text.fit(text, w, BODY, false), x, y + 4, BODY, T.muted, false);
    }

    private float headHeight(Setting<?> s, float w, boolean compact) {
        return compact || s.description().isEmpty() ? 17 : 24 + (lines(s.description(), labelWidth(s, w)).size() - 1) * Text.height(SMALL);
    }

    /** Small text wrapped to at most two lines, the second cut with "…" if it's still longer. */
    private static List<String> lines(String text, float w) {
        if (text == null || text.isEmpty()) return java.util.Collections.emptyList();
        List<String> all = Text.wrap(text, w, SMALL, false);
        if (all.size() <= 2) {
            List<String> out = new ArrayList<>();
            for (String l : all) out.add(Text.fit(l, w, SMALL, false));
            return out;
        }
        StringBuilder rest = new StringBuilder();
        for (int i = 1; i < all.size(); i++) rest.append(i > 1 ? " " : "").append(all.get(i));
        List<String> out = new ArrayList<>();
        out.add(Text.fit(all.get(0), w, SMALL, false));
        out.add(Text.fit(rest.toString(), w, SMALL, false));
        return out;
    }

    /** Room for a row's label and description: the row less its control (picks and columns go under them). */
    private float labelWidth(Setting<?> s, float w) {
        if (s.type() == SettingType.PICKS) return w - 16;
        return Math.max(w * 0.35f, w - 16 - controlWidth(s, w) - 8);
    }

    /** How wide a row's control is drawn. */
    private float controlWidth(Setting<?> s, float w) {
        switch (s.type()) {
            case TOGGLE: return 28;
            case COLUMNS: return 46;
            case SLIDER: return 114;
            case TEXT: return 100;
            case KEY: return 60;
            case COLOR: return 20;
            case BUTTON: return Text.width(s.label(), BODY, true) + 14;
            case CHOICE: {
                List<String> labels = s.optionLabels();
                float total = 4, widest = 0;
                for (String l : labels) {
                    float lw = Text.width(l, BODY, false);
                    total += lw + 10;
                    widest = Math.max(widest, lw);
                }
                if (labels.size() <= 4 && total <= w * 0.62f) return total;   // shown as a segmented control
                return Math.max(widest + 14, 44) + 31;   // the name's box and an arrow button each side
            }
            default: return w * 0.5f;
        }
    }

    private float rowHeight(Setting<?> s, float w, boolean compact) {
        if (s.type() == SettingType.SOURCE) {
            MenuModel.SourceRow r = sourceRowFor(s);
            return r == null ? 0 : sourceHeight(r);
        }
        float h = headHeight(s, w, compact);
        if (s.type() == SettingType.PICKS) h += chipRows(s, w) * (CHIP_H + CHIP_GAP) + 3;
        if (s.type() == SettingType.COLUMNS) h += columnsHeight();
        return h;
    }

    private static final float CHIP_H = 12, CHIP_GAP = 3;

    /** A pick's chip: its order number (or +), then its name. */
    private static float chipWidth(String label) { return Text.width(label, BODY, false) + 17; }

    private static int chipRows(Setting<?> s, float w) {
        float avail = w - 16, cx = 0;
        int rows = 1;
        for (String l : s.optionLabels()) {
            float cw = chipWidth(l);
            if (cx > 0 && cx + cw > avail) {
                rows++;
                cx = 0;
            }
            cx += cw + CHIP_GAP;
        }
        return rows;
    }

    // ------------------------------------------------------------------ a section's settings: list, compact, tiles or table

    /** How tall a section's settings are drawn (under its title and description). */
    private float bodyHeight(Section sec, List<Setting<?>> items, float w) {
        if (!sec.columns().isEmpty()) return gridHeight(sec.columns(), items);
        Section.Layout layout = sec.layout();
        float h = 0;
        List<Setting<?>> rest = items;
        if (layout == Section.Layout.TILES) {
            List<Setting<?>> tiles = new ArrayList<>();
            rest = new ArrayList<>();
            for (Setting<?> s : items) (s.type() == SettingType.TOGGLE ? tiles : rest).add(s);
            h += tilesHeight(tiles.size(), w);
        }
        boolean compact = layout != Section.Layout.LIST;
        for (Setting<?> s : rest) h += rowHeight(s, w, compact);
        return h;
    }

    private void drawBody(MenuModel.Page page, Section sec, List<Setting<?>> items, float x, float y, float w,
                          float clipTop, float clipH) {
        if (!sec.columns().isEmpty()) {
            drawGrid(page, sec.columns(), items, x, y, w, clipTop, clipH);
            return;
        }
        Section.Layout layout = sec.layout();
        List<Setting<?>> rest = items;
        if (layout == Section.Layout.TILES) {
            List<Setting<?>> tiles = new ArrayList<>();
            rest = new ArrayList<>();
            for (Setting<?> s : items) (s.type() == SettingType.TOGGLE ? tiles : rest).add(s);
            drawTiles(page, tiles, x, y, w, clipTop, clipH);
            y += tilesHeight(tiles.size(), w);
        }
        boolean compact = layout != Section.Layout.LIST;
        for (Setting<?> s : rest) {
            float rh = rowHeight(s, w, compact);
            drawRow(page, s, x, y, w, rh, y + rh > clipTop && y < clipTop + clipH, clipTop, clipH, compact);
            y += rh;
        }
    }

    private static final float TILE_H = 17, TILE_GAP = 3, TILE_MIN = 104;

    /** Tiles per line: as many as fit at {@link #TILE_MIN} wide, at least two. */
    private static int tileCols(float w) { return Math.max(2, (int) ((w - 16 + TILE_GAP) / (TILE_MIN + TILE_GAP))); }

    private static float tilesHeight(int n, float w) {
        if (n == 0) return 0;
        int rows = (n + tileCols(w) - 1) / tileCols(w);
        return rows * (TILE_H + TILE_GAP) + 3;
    }

    /** Toggles as tiles a few to a line: the name and a switch; the whole tile flips it, hovering shows what it does. */
    private void drawTiles(MenuModel.Page page, List<Setting<?>> tiles, float x, float y, float w, float clipTop, float clipH) {
        int cols = tileCols(w);
        float tw = (w - 16 - TILE_GAP * (cols - 1)) / cols;
        for (int i = 0; i < tiles.size(); i++) {
            @SuppressWarnings("unchecked") Setting<Boolean> b = (Setting<Boolean>) tiles.get(i);
            float tx = x + 8 + (i % cols) * (tw + TILE_GAP), ty = y + 1 + (i / cols) * (TILE_H + TILE_GAP);
            if (ty + TILE_H <= clipTop || ty >= clipTop + clipH) continue;
            boolean on = Boolean.TRUE.equals(b.get()), live = b.active();
            boolean hv = hover(tx, ty, tw, TILE_H) && mouseY >= clipTop && mouseY < clipTop + clipH;
            float fade = Paint.fade;
            if (!live) Paint.fade = fade * OFF_FADE;
            control(tx, ty, tw, TILE_H, hv && live ? T.ctrlHover : T.ctrl);
            Text.draw(Text.fit(b.label(), tw - 32, BODY, false), tx + 6, ty + (TILE_H - Text.height(BODY)) / 2, BODY, on ? T.text : T.muted, false);
            drawSwitch(tx + tw - 22, ty + (TILE_H - 10) / 2, on);
            Paint.fade = fade;
            if (live) hit(page.id() + "/" + b.key(), tx, ty, tw, TILE_H, () -> b.set(!on));
            if (hv) tip(b.description());
        }
    }

    /** Text shown by the mouse this frame (drawn over everything at the end), or null. */
    private String tipText;

    private void tip(String text) {
        if (text != null && !text.isEmpty()) tipText = text;
    }

    private void drawTip(int W, int H) {
        String text = tipText;
        tipText = null;
        if (text == null) return;
        float maxW = 150;
        List<String> ls = Text.wrap(text, maxW, SMALL, false);
        float tw = 0;
        for (String l : ls) tw = Math.max(tw, Text.width(l, SMALL, false));
        float lh = Text.height(SMALL) + 1, bw = tw + 10, bh = ls.size() * lh + 7;
        float bx = Math.min(mouseX + 8, W - bw - 4), by = mouseY + 12;
        if (by + bh > H - 4) by = mouseY - bh - 4;
        if (T.shadow != 0) Paint.shadow(bx, by, bw, bh, R_CTRL, 4, 1, Paint.alpha(T.shadow, 0.5f));
        Paint.round(bx, by, bw, bh, R_CTRL, T.light ? 0xF2FFFFFF : 0xF21A1A22);
        if (T.ctrlBorder != 0) Paint.ring(bx, by, bw, bh, R_CTRL, Math.max(Paint.pixel, 0.5f), T.ctrlBorder);
        for (int i = 0; i < ls.size(); i++) Text.draw(ls.get(i), bx + 5, by + 4 + i * lh, SMALL, T.text, false);
    }

    private static final float GRID_HEAD = 10, GRID_ROW = 15;

    /** A table of toggles (alert routes): a header with the column names, then one row per name. */
    private static float gridHeight(List<String> cols, List<Setting<?>> items) {
        return GRID_HEAD + (items.size() + cols.size() - 1) / cols.size() * GRID_ROW;
    }

    private void drawGrid(MenuModel.Page page, List<String> cols, List<Setting<?>> items, float x, float y, float w,
                          float clipTop, float clipH) {
        int n = cols.size();
        float[] cx = new float[n];
        float right = x + w - 8;
        for (int i = n - 1; i >= 0; i--) {   // columns from the right, each as wide as its name
            float cw = Math.max(24, Text.width(cols.get(i), SMALL, false) + 6);
            cx[i] = right - cw / 2;
            right -= cw;
        }
        float labelW = right - x - 12;
        for (int i = 0; i < n; i++) {
            String c = cols.get(i);
            Text.draw(c, cx[i] - Text.width(c, SMALL, false) / 2, y + 1, SMALL, T.muted, false);
        }
        float ry = y + GRID_HEAD;
        for (int r = 0; r * n < items.size(); r++, ry += GRID_ROW) {
            boolean visible = ry + GRID_ROW > clipTop && ry < clipTop + clipH;
            boolean rowHover = hover(x + 3, ry, w - 6, GRID_ROW) && mouseY >= clipTop && mouseY < clipTop + clipH;
            if (rowHover) Paint.round(x + 3, ry, w - 6, GRID_ROW, R_CTRL, T.rowHover);
            String label = items.get(r * n).label();
            int colon = label.lastIndexOf(": ");
            if (colon > 0) label = label.substring(0, colon);
            Text.draw(Text.fit(label, labelW, BODY, false), x + 8, ry + (GRID_ROW - Text.height(BODY)) / 2, BODY, T.text, false);
            for (int i = 0; i < n && r * n + i < items.size(); i++) {
                Setting<?> s = items.get(r * n + i);
                if (s.type() != SettingType.TOGGLE) continue;
                @SuppressWarnings("unchecked") Setting<Boolean> b = (Setting<Boolean>) s;
                boolean on = Boolean.TRUE.equals(b.get()), live = b.active();
                float sx = cx[i] - 9, sy = ry + (GRID_ROW - 10) / 2;
                float fade = Paint.fade;
                if (!live) Paint.fade = fade * OFF_FADE;
                drawSwitch(sx, sy, on);
                Paint.fade = fade;
                if (visible && live) hit(page.id() + "/" + s.key(), sx - 2, sy - 2, 22, 14, () -> b.set(!on));
            }
        }
    }

    /** The Sources and keys page, whose rows source settings show (and whose key and switch they change). */
    private MenuModel.Page sourcesPage() {
        for (MenuModel.Page p : model.pages()) if (MenuModel.SOURCES.equals(p.id())) return p;
        return null;
    }

    private MenuModel.SourceRow sourceRowFor(Setting<?> s) {
        MenuModel.Page sp = sourcesPage();
        List<MenuModel.SourceRow> rows = sp == null ? null : sp.sources();
        if (rows == null) return null;
        String id = s.key().substring(s.key().lastIndexOf('.') + 1).replaceFirst("^source-", "");   // its key is "source-" + id
        for (MenuModel.SourceRow r : rows) if (r.id.equals(id)) return r;
        return null;
    }

    private void drawRow(MenuModel.Page page, Setting<?> s, float x, float y, float w, float h, boolean visible,
                         float clipTop, float clipH, boolean compact) {
        String id = page.id() + "/" + s.key();
        if (s.type() == SettingType.SOURCE) {   // the same row as on Sources and keys, its own ids
            MenuModel.SourceRow r = sourceRowFor(s);
            if (r == null) return;
            Runnable remove = page.remover(s.key());
            if (remove == null) {
                sourceRow(sourcesPage(), id, r, x, y, w, clipTop, clipH, true, 2);
                return;
            }
            // one the player added: a Remove button beside it
            float bw = Text.width("Remove", BODY, true) + 14;
            sourceRow(sourcesPage(), id, r, x, y, w - bw - 6, clipTop, clipH, true, 2);
            boolean shown = y + rowHeight(s, w, compact) > clipTop && y < clipTop + clipH;
            smallButton(id + ".remove", "Remove", x + w - 8, y + 7 + (Text.height(BODY) - 13) / 2, visible && shown, remove);
            return;
        }
        // greyed out and not clickable while a switch it needs is off
        boolean live = s.active();
        float fade = Paint.fade;
        if (!live) Paint.fade = fade * OFF_FADE;
        try {
            drawRowBody(page, s, id, x, y, w, h, visible && live, clipTop, clipH, compact);
        } finally {
            Paint.fade = fade;
        }
    }

    /** How faint a setting is while a switch it needs is off. */
    private static final float OFF_FADE = 0.4f;

    private void drawRowBody(MenuModel.Page page, Setting<?> s, String id, float x, float y, float w, float h, boolean visible,
                             float clipTop, float clipH, boolean compact) {
        boolean rowHover = visible && hover(x + 3, y, w - 6, h) && mouseY >= clipTop && mouseY < clipTop + clipH;
        if (rowHover) Paint.round(x + 3, y, w - 6, h, R_CTRL, T.rowHover);
        if (rowHover && compact) tip(s.description());
        // the label and description get the row less the control beside them (two lines at most)
        float labelW = labelWidth(s, w), head = headHeight(s, w, compact);
        float ly = y + (compact || s.description().isEmpty() ? (head - Text.height(BODY)) / 2 : 4);
        Text.draw(Text.fit(s.label(), labelW, BODY, false), x + 8, ly, BODY, T.text, false);
        List<String> desc = compact ? java.util.Collections.<String>emptyList() : lines(s.description(), labelW);
        for (int i = 0; i < desc.size(); i++) {
            Text.draw(desc.get(i), x + 8, ly + Text.height(BODY) + i * Text.height(SMALL), SMALL, T.muted, false);
        }
        float right = x + w - 8, cy = y + (s.type() == SettingType.PICKS || s.type() == SettingType.COLUMNS ? head : h) / 2;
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
            case SOURCES: drawUrlField(page, id, s, right, cy, controlWidth(s, w), clickable); break;
            case KEY: drawKey(id, s, right, cy, clickable); break;
            case COLOR: drawColor(id, s, right, cy, clickable); break;
            case PICKS: drawPicks(page, id, s, x + 8, y + head, w - 16, clickable); break;
            case COLUMNS:
                drawAddButton(page, id, s, right, y + head / 2, clickable);
                drawColumns(page, id, s, x + 8, y + head, w - 16, clickable);
                break;
            case BUTTON: {
                float bw = Text.width(s.label(), BODY, true) + 14;
                boolean bh = hover(right - bw, cy - 6.5f, bw, 13);
                control(right - bw, cy - 6.5f, bw, 13, bh ? T.ctrlHover : T.ctrl);
                Text.draw(s.label(), right - bw + 7, cy - Text.height(BODY) / 2, BODY, T.text, true);
                String key = s.key();
                if (clickable) hit(id, right - bw, cy - 6.5f, bw, 13, () -> page.press(key));
                break;
            }
            default: break;
        }
    }

    private void drawSwitch(float x, float y, boolean on) {
        if (on && T.glow != 0) Paint.shadow(x, y, 18, 10, 5, 4, Paint.alpha(T.glow, 0.45f));
        Paint.round(x, y, 18, 10, 5, on ? T.accent : T.track);
        float kx = on ? x + 13 : x + 5;
        if (T.light) Paint.shadow(kx - 3.6f, y + 1.4f, 7.2f, 7.2f, 3.6f, 1.2f, 0.6f, 0x33000000);
        Paint.circle(kx, y + 5, 3.6f, on ? T.knob : T.knobOff);
    }

    /** A control's background: fill plus the theme's thin border. */
    private void control(float x, float y, float w, float h, int fill) {
        Paint.round(x, y, w, h, R_CTRL, fill);
        if (T.ctrlBorder != 0) Paint.ring(x, y, w, h, R_CTRL, Math.max(Paint.pixel, 0.5f), T.ctrlBorder);
    }

    private void drawSlider(String id, Setting<?> s, float right, float cy, boolean clickable) {
        double v = ((Number) s.get()).doubleValue();
        String val = s.get() instanceof Integer ? String.valueOf(s.get()) : trimNumber(v, s.step());
        float valW = 26, tw = 84, tx = right - valW - tw - 4;
        double t = s.max() > s.min() ? (v - s.min()) / (s.max() - s.min()) : 0;
        Paint.round(tx, cy - 1.5f, tw, 3, 1.5f, T.track);
        if (T.topLine != null) Paint.roundGradient(tx, cy - 1.5f, (float) (tw * t), 3, 1.5f, T.topLine[1], T.topLine[2]);
        else Paint.round(tx, cy - 1.5f, (float) (tw * t), 3, 1.5f, T.accent);
        float kx = tx + (float) (tw * t);
        boolean active = dragging != null && id.equals(dragging.id);
        float kr = active ? 4.6f : 4f;
        if (T.light) Paint.shadow(kx - kr, cy - kr, kr * 2, kr * 2, kr, 1.5f, 0.6f, 0x38000000);
        if (T.glow != 0) Paint.shadow(kx - kr, cy - kr, kr * 2, kr * 2, kr, 3, Paint.alpha(T.glow, 0.5f));
        Paint.circle(kx, cy, kr, 0xFFFFFFFF);
        Text.draw(val, right - Text.width(val, BODY, false), cy - Text.height(BODY) / 2, BODY, T.text, false);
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
            control(x, cy - h / 2, total, h, T.ctrl);
            float ix = x + 2;
            for (int i = 0; i < opts.size(); i++) {
                float iw = Text.width(labels.get(i), BODY, false) + 10;
                boolean on = i == sel;
                if (on) Paint.round(ix, cy - h / 2 + 1.5f, iw, h - 3, R_CTRL - 1, T.accent);
                else if (hover(ix, cy - h / 2, iw, h)) Paint.round(ix, cy - h / 2 + 1.5f, iw, h - 3, R_CTRL - 1, T.ctrlHover);
                Text.draw(labels.get(i), ix + 5, cy - Text.height(BODY) / 2, BODY, on ? T.accentText : T.muted, on);
                String opt = opts.get(i);
                if (clickable) hit(id + "#" + opt, ix, cy - h / 2, iw, h, () -> page.setText(key, opt));
                ix += iw;
            }
        } else {   // too many or too wide: arrow buttons either side step through, the name opens a list
            String name = labels.get(sel);
            float ab = 13, gap = 2.5f, bw = Math.max(Text.width(name, BODY, false) + 14, 44);
            float rx = right - ab, bx = rx - gap - bw, lx = bx - gap - ab, by = cy - 6.5f;
            boolean open = id.equals(listOpen);
            control(bx, by, bw, 13, open || hover(bx, by, bw, 13) ? T.ctrlHover : T.ctrl);
            Runnable back = () -> page.setText(key, opts.get((sel - 1 + opts.size()) % opts.size()));
            Runnable next = () -> page.setText(key, opts.get((sel + 1) % opts.size()));
            boolean hl = hover(lx, by, ab, 13), hr = hover(rx, by, ab, 13);
            control(lx, by, ab, 13, hl ? T.ctrlHover : T.ctrl);
            control(rx, by, ab, 13, hr ? T.ctrlHover : T.ctrl);
            Text.draw("<", lx + (ab - Text.width("<", BODY, false)) / 2, cy - Text.height(BODY) / 2, BODY, hl ? T.text : T.muted, false);
            Text.draw(">", rx + (ab - Text.width(">", BODY, false)) / 2 + 0.5f, cy - Text.height(BODY) / 2, BODY, hr ? T.text : T.muted, false);
            Text.draw(name, bx + (bw - Text.width(name, BODY, false)) / 2, cy - Text.height(BODY) / 2, BODY, T.text, false);
            if (clickable) {
                hit(id, bx, by, bw, 13, () -> {
                    if (id.equals(listOpen)) {
                        listOpen = null;
                        return;
                    }
                    listOpen = id;
                    listPage = page;
                    listSetting = s;
                });
                hit(id + "<", lx, by, ab, 13, () -> {
                    listOpen = null;
                    back.run();
                });
                hit(id + ">", rx, by, ab, 13, () -> {
                    listOpen = null;
                    next.run();
                });
            }
            prevChoice.put(id, back);
            if (open) {
                listX = right;
                listY = by + 15;
                listW = bw;
            }
        }
    }

    /** Picks: one chip per option, numbered in the order picked; click adds at the end or takes out. */
    @SuppressWarnings("unchecked")
    private void drawPicks(MenuModel.Page page, String id, Setting<?> s, float x, float y, float w, boolean clickable) {
        List<String> opts = s.options(), labels = s.optionLabels();
        if (labels.size() != opts.size()) labels = opts;   // live picks changing between the two reads
        List<String> picked = (List<String>) s.get();
        boolean full = picked.size() >= (int) s.max();
        String key = s.key();
        float cx = 0, cyy = y;
        for (int i = 0; i < opts.size(); i++) {
            String opt = opts.get(i), label = labels.get(i);
            float cw = chipWidth(label);
            if (cx > 0 && cx + cw > w) {
                cx = 0;
                cyy += CHIP_H + CHIP_GAP;
            }
            float bx = x + cx;
            int at = picked.indexOf(opt);
            boolean on = at >= 0, dim = !on && full, hv = hover(bx, cyy, cw, CHIP_H);
            if (on) Paint.round(bx, cyy, cw, CHIP_H, R_CTRL, T.accent);
            else control(bx, cyy, cw, CHIP_H, hv && !dim ? T.ctrlHover : T.ctrl);
            String mark = on ? String.valueOf(at + 1) : "+";
            float ty = cyy + (CHIP_H - Text.height(BODY)) / 2;
            int markColour = on ? Paint.alpha(T.accentText, 0.7f) : dim ? Paint.alpha(T.muted, 0.4f) : T.muted;
            Text.draw(mark, bx + 4 + (7 - Text.width(mark, BODY, false)) / 2, ty, BODY, markColour, false);
            Text.draw(label, bx + 12, ty, BODY, on ? T.accentText : dim ? Paint.alpha(T.muted, 0.6f) : T.text, on);
            if (clickable) hit(id + "#" + opt, bx, cyy, cw, CHIP_H, () -> {
                List<String> next = new ArrayList<>(picked);
                if (on) next.remove(opt);
                else if (!full) next.add(opt);
                else return;
                page.setText(key, String.join(",", next));
            });
            cx += cw + CHIP_GAP;
        }
    }

    // ------------------------------------------------------------------ columns: an example tab list

    private static final float TAB_HEAD = 10, TAB_ROW = 10, TAB_PAD = 3;
    /** The example players' names in the editor (each column shows its sample cell for them). */
    private static final String[] SAMPLE_NAMES = {"\u00a7b[MVP\u00a7c+\u00a7b] Steve", "\u00a7a[VIP] Alex", "\u00a77Sam"};

    private static float columnsHeight() { return TAB_PAD * 2 + TAB_HEAD + TAB_ROW * SAMPLE_NAMES.length + 4; }

    /** A column being dragged to a new place. */
    private static final class ColDrag {
        final String id, opt;
        final MenuModel.Page page;
        final Setting<?> setting;
        final float colX, left;   // the column's left edge when it was picked up; the first column's
        final float[] widths;     // every column's width then
        final int index;
        float grab, start, mx;    // where on the column it was picked up; where the mouse went down; where it is
        boolean moved;

        ColDrag(String id, MenuModel.Page page, Setting<?> setting, String opt, float colX, float left, float[] widths, int index) {
            this.id = id;
            this.page = page;
            this.setting = setting;
            this.opt = opt;
            this.colX = colX;
            this.left = left;
            this.widths = widths;
            this.index = index;
        }

        /** Where it lands among the other columns: how many of them sit left of its middle. */
        int target() {
            float centre = mx - grab + widths[index] / 2, px = left;
            int t = 0;
            for (int i = 0; i < widths.length; i++) {
                if (i == index) continue;
                if (px + widths[i] / 2 < centre) t++;
                px += widths[i];
            }
            return t;
        }
    }

    private ColDrag colDrag;

    private static ColumnOption columnOf(Setting<?> s, String opt) {
        int at = s.options().indexOf(opt);
        List<ColumnOption> all = s.columnOptions();
        return at >= 0 && at < all.size() ? all.get(at) : ColumnOption.of(opt, opt, "");
    }

    /** Example rows with the picked columns; drag one to move it, its x takes it out. */
    @SuppressWarnings("unchecked")
    private void drawColumns(MenuModel.Page page, String id, Setting<?> s, float x, float y, float w, boolean clickable) {
        List<String> picked = (List<String>) s.get();
        float h = columnsHeight() - 4;
        Paint.round(x, y, w, h, R_CTRL, 0xE617171E);   // dark like the game's tab in every theme, so its colours read true
        float nameW = 0;
        for (String n : SAMPLE_NAMES) nameW = Math.max(nameW, Text.width(n, SMALL, false));
        nameW += 10;
        float headY = y + TAB_PAD, rowsY = headY + TAB_HEAD, textDy = (TAB_ROW - Text.height(SMALL)) / 2;
        for (int r = 0; r < SAMPLE_NAMES.length; r++) Text.draw(SAMPLE_NAMES[r], x + 5, rowsY + r * TAB_ROW + textDy, SMALL, 0xFFFFFFFF, false);
        int n = picked.size();
        float left = x + nameW, avail = x + w - 3 - left;
        if (n == 0) {
            Text.draw("No columns", left, rowsY + textDy, SMALL, 0xFF8A8A96, false);
            return;
        }
        ColumnOption[] cols = new ColumnOption[n];
        float[] cw = new float[n];
        float total = 0;
        for (int i = 0; i < n; i++) {
            cols[i] = columnOf(s, picked.get(i));
            float c = Text.width(cols[i].heading(), SMALL, false);
            for (String cell : cols[i].samples()) c = Math.max(c, Text.width(cell, SMALL, false));
            cw[i] = c + 10;
            total += cw[i];
        }
        if (total > avail) for (int i = 0; i < n; i++) cw[i] *= avail / total;   // shrunk together to fit
        // while one is dragged, the others close up around the gap where it would land
        ColDrag d = colDrag != null && colDrag.id.equals(id) && colDrag.moved ? colDrag : null;
        int dragged = d == null ? -1 : picked.indexOf(d.opt);
        if (dragged < 0) d = null;
        float[] cx = new float[n];
        if (d != null) {
            float dx = clamp(d.mx - d.grab, left, x + w - 3 - cw[dragged]);
            int target = d.target();
            float ox = left;
            int slot = 0;
            for (int i = 0; i < n; i++) {
                if (i == dragged) continue;
                if (slot++ == target) ox += cw[dragged];
                cx[i] = ox;
                ox += cw[i];
            }
            cx[dragged] = dx;
        } else {
            float ox = left;
            for (int i = 0; i < n; i++) {
                cx[i] = ox;
                ox += cw[i];
            }
        }
        boolean busy = colDrag != null && colDrag.moved;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < n; i++) {
                if ((pass == 1) != (i == dragged)) continue;   // the dragged one on top
                float colX = cx[i], tw = cw[i] - 6;
                boolean hv = !busy && clickable && hover(colX, y, cw[i], h);
                if (i == dragged) {
                    if (T.shadow != 0) Paint.shadow(colX, y + 1, cw[i], h - 2, R_CTRL, 4, 1, T.shadow);
                    Paint.round(colX, y + 1, cw[i], h - 2, R_CTRL, 0xFF2C2A36);
                } else if (hv) {
                    Paint.round(colX, y + 1, cw[i], h - 2, R_CTRL, 0x1CFFFFFF);
                }
                String head = Text.fit(cols[i].heading(), tw, SMALL, false);   // right-aligned, like the game's tab
                Text.draw(head, colX + cw[i] - 5 - Text.width(head, SMALL, false), headY + 1, SMALL, 0xFFA0A0AC, false);
                for (int r = 0; r < SAMPLE_NAMES.length; r++) {
                    String cell = Text.fit(r < cols[i].samples().size() ? cols[i].samples().get(r) : "", tw, SMALL, false);
                    Text.draw(cell, colX + cw[i] - 5 - Text.width(cell, SMALL, false), rowsY + r * TAB_ROW + textDy, SMALL, 0xFFFFFFFF, false);
                }
                if (!clickable || busy) continue;
                String opt = picked.get(i);
                Hit col = hit(id + "#" + opt, colX, y, cw[i], h, null);
                col.column = new ColDrag(id, page, s, opt, colX, left, cw.clone(), i);
                if (hv) {   // the x in its corner takes it out
                    float bs = 8, bx = colX + cw[i] - bs + 2, by = y - 2;
                    boolean xh = hover(bx, by, bs, bs);
                    Paint.round(bx, by, bs, bs, bs / 2, xh ? T.bad : Paint.alpha(T.bad, 0.85f));
                    Text.draw("\u00d7", bx + (bs - Text.width("\u00d7", SMALL, true)) / 2, by + (bs - Text.height(SMALL)) / 2, SMALL, 0xFFFFFFFF, true);
                    String key = s.key();
                    hit(id + "#" + opt + ".x", bx, by, bs, bs, () -> {
                        List<String> next = new ArrayList<>(picked);
                        next.remove(opt);
                        page.setText(key, String.join(",", next));
                    });
                }
            }
        }
    }

    /** "+ Add" at the top right of a columns setting (or how many there are, when full). */
    @SuppressWarnings("unchecked")
    private void drawAddButton(MenuModel.Page page, String id, Setting<?> s, float right, float cy, boolean clickable) {
        int n = ((List<String>) s.get()).size(), max = (int) s.max();
        if (n >= max) {
            String t = n + " of " + max;
            Text.draw(t, right - Text.width(t, SMALL, false), cy - Text.height(SMALL) / 2, SMALL, T.muted, false);
            return;
        }
        String label = "+ Add";
        float bw = Text.width(label, BODY, true) + 12, bx = right - bw, by = cy - 6.5f;
        boolean open = (id + "+").equals(addOpen);
        control(bx, by, bw, 13, open || hover(bx, by, bw, 13) ? T.ctrlHover : T.ctrl);
        Text.draw(label, bx + 6, cy - Text.height(BODY) / 2, BODY, T.text, true);
        if (clickable) hit(id + "+", bx, by, bw, 13, () -> {
            if (open) {
                closeAdd();
                return;
            }
            addOpen = id + "+";
            addPage = page;
            addSetting = s;
            addConfirm = null;
        });
        if (open) {
            addX = right;
            addY = by + 15;
        }
    }

    private String addOpen;          // "page/key+" whose add list is open
    private MenuModel.Page addPage;
    private Setting<?> addSetting;
    private String addConfirm;       // an option waiting for the player to confirm its warning
    private float addX, addY;

    private void closeAdd() {
        addOpen = addConfirm = null;
        addPage = null;
        addSetting = null;
    }

    /** The columns not shown yet, under their groups; one with a warning asks first. Drawn over everything. */
    @SuppressWarnings("unchecked")
    private void drawAddList() {
        if (addOpen == null || addSetting == null || addPage == null) return;
        Setting<?> s = addSetting;
        MenuModel.Page page = addPage;
        String id = addOpen, key = s.key();
        List<String> picked = (List<String>) s.get();
        if (addConfirm != null) {
            ColumnOption c = columnOf(s, addConfirm);
            float pw = 160;
            List<String> lines = Text.wrap(c.warning(), pw - 16, BODY, false);
            float ph = 10 + lines.size() * Text.height(BODY) + 25;
            float px = addX - pw, py = Math.max(4, Math.min(addY, screenH - ph - 4));
            popup(px, py, pw, ph);
            hit(id + addConfirm + ":", px, py, pw, ph, null);
            float ty = py + 7;
            for (String l : lines) {
                Text.draw(l, px + 8, ty, BODY, T.text, false);
                ty += Text.height(BODY);
            }
            String opt = addConfirm;
            float by = py + ph - 19, okW = Text.width("Add", BODY, true) + 14, noW = Text.width("Cancel", BODY, true) + 14;
            float okX = px + pw - 8 - okW, noX = okX - 4 - noW;
            Paint.round(okX, by, okW, 13, R_CTRL, hover(okX, by, okW, 13) ? T.accentHover : T.accent);
            Text.draw("Add", okX + 7, by + (13 - Text.height(BODY)) / 2, BODY, T.accentText, true);
            control(noX, by, noW, 13, hover(noX, by, noW, 13) ? T.ctrlHover : T.ctrl);
            Text.draw("Cancel", noX + 7, by + (13 - Text.height(BODY)) / 2, BODY, T.text, true);
            hit(id + opt + ":ok", okX, by, okW, 13, () -> {
                List<String> next = new ArrayList<>(picked);
                next.add(opt);
                closeAdd();
                page.setText(key, String.join(",", next));
            });
            hit(id + opt + ":cancel", noX, by, noW, 13, () -> addConfirm = null);
            return;
        }
        List<String> opts = s.options();
        // rows: group headings and the options left to add
        List<String> rows = new ArrayList<>();
        String group = null;
        for (String o : opts) {
            if (picked.contains(o)) continue;
            ColumnOption c = columnOf(s, o);
            if (!c.group().equals(group)) {
                group = c.group();
                if (!group.isEmpty()) rows.add("\u0000" + group);
            }
            rows.add(o);
        }
        float rowH = 11;
        int perCol = Math.max(1, (int) ((screenH - 8 - 6) / rowH));
        int ncol = (rows.size() + perCol - 1) / perCol, nrow = Math.min(rows.size(), perCol);
        float colW = 60;
        for (String r : rows) colW = Math.max(colW, Text.width(r.startsWith("\u0000") ? r.substring(1) : r, BODY, false) + 22);
        float pw = colW * ncol + 6, ph = nrow * rowH + 6;
        float px = addX - pw, py = Math.max(4, Math.min(addY, screenH - ph - 4));
        popup(px, py, pw, ph);
        hit(id + ":", px, py, pw, ph, null);   // its padding isn't a click on what's under it
        for (int i = 0; i < rows.size(); i++) {
            float ix = px + 3 + (i / perCol) * colW, iy = py + 3 + (i % perCol) * rowH;
            String r = rows.get(i);
            if (r.startsWith("\u0000")) {
                Text.draw(r.substring(1).toUpperCase(Locale.ROOT), ix + 5, iy + (rowH - Text.height(SMALL)) / 2 + 1, SMALL, T.section, true);
                continue;
            }
            ColumnOption c = columnOf(s, r);
            boolean hv = hover(ix, iy, colW, rowH);
            if (hv) Paint.round(ix, iy, colW, rowH, R_CTRL - 1, T.ctrlHover);
            Text.draw("+", ix + 5, iy + (rowH - Text.height(BODY)) / 2, BODY, T.muted, false);
            Text.draw(r, ix + 13, iy + (rowH - Text.height(BODY)) / 2, BODY, T.text, false);
            if (!c.warning().isEmpty()) Text.draw("!", ix + colW - 9, iy + (rowH - Text.height(BODY)) / 2, BODY, T.bad, true);
            hit(id + r, ix, iy, colW, rowH, () -> {
                if (!c.warning().isEmpty()) {
                    addConfirm = r;
                    return;
                }
                List<String> next = new ArrayList<>(picked);
                next.add(r);
                closeAdd();
                page.setText(key, String.join(",", next));
            });
        }
    }

    private void popup(float px, float py, float pw, float ph) {
        if (T.shadow != 0) Paint.shadow(px, py, pw, ph, R_CTRL, 6, 1, T.shadow);
        Paint.round(px, py, pw, ph, R_CTRL, T.light ? 0xFFFFFFFF : 0xFF0E0C14);
        if (T.border != 0) Paint.ring(px, py, pw, ph, R_CTRL, Math.max(Paint.pixel, 0.5f), T.border);
    }

    // ------------------------------------------------------------------ a choice's list

    private String listOpen;            // "page/key" whose list is open
    private MenuModel.Page listPage;
    private Setting<?> listSetting;
    private float listX, listY, listW;
    private int screenH = 240;

    /** A long choice's options, over everything else (so drawn last); split into columns if too tall. */
    private void drawList() {
        if (listOpen == null || listSetting == null || listPage == null) return;
        List<String> opts = listSetting.options(), labels = listSetting.optionLabels();
        Object cur = listSetting.get();
        String curName = cur instanceof Enum ? ((Enum<?>) cur).name() : String.valueOf(cur);
        float rowH = 12;
        int perCol = Math.max(1, (int) ((screenH - 8 - 6) / rowH));
        int cols = (opts.size() + perCol - 1) / perCol, rows = Math.min(opts.size(), perCol);
        float colW = 0;
        for (String l : labels) colW = Math.max(colW, Text.width(l, BODY, false) + 14);
        if (cols == 1) colW = Math.max(colW, listW - 6);
        float pw = colW * cols + 6, ph = rows * rowH + 6;
        float px = listX - pw, py = Math.max(4, Math.min(listY, screenH - ph - 4));
        if (T.shadow != 0) Paint.shadow(px, py, pw, ph, R_CTRL, 6, 1, T.shadow);
        Paint.round(px, py, pw, ph, R_CTRL, T.light ? 0xFFFFFFFF : 0xFF0E0C14);
        if (T.border != 0) Paint.ring(px, py, pw, ph, R_CTRL, Math.max(Paint.pixel, 0.5f), T.border);
        hit(listOpen + "#", px, py, pw, ph, null);   // the list's own padding isn't a click on what's under it
        String key = listSetting.key();
        MenuModel.Page page = listPage;
        for (int i = 0; i < opts.size(); i++) {
            float ix = px + 3 + (i / perCol) * colW, iy = py + 3 + (i % perCol) * rowH;
            boolean on = opts.get(i).equals(curName), hv = hover(ix, iy, colW, rowH);
            if (on) Paint.round(ix, iy, colW, rowH, R_CTRL - 1, T.accent);
            else if (hv) Paint.round(ix, iy, colW, rowH, R_CTRL - 1, T.ctrlHover);
            Text.draw(labels.get(i), ix + 6, iy + (rowH - Text.height(BODY)) / 2, BODY, on ? T.accentText : T.text, on);
            String opt = opts.get(i);
            hit(listOpen + "#" + opt, ix, iy, colW, rowH, () -> {
                listOpen = null;
                page.setText(key, opt);
            });
        }
    }

    private final java.util.Map<String, Runnable> prevChoice = new java.util.HashMap<>();

    private void drawTextField(String id, Setting<?> s, float right, float cy, boolean clickable) {
        float fw = 100, fh = 13, fx = right - fw;
        boolean editing = id.equals(focused);
        Paint.round(fx, cy - fh / 2, fw, fh, R_CTRL, T.ctrl);
        int edge = editing ? T.accent : T.ctrlBorder != 0 ? T.ctrlBorder : T.track;
        Paint.ring(fx, cy - fh / 2, fw, fh, R_CTRL, editing ? 0.75f : Math.max(Paint.pixel, 0.5f), edge);
        String shown = editing ? typed.toString() : String.valueOf(s.get());
        float maxW = fw - 10;
        String visible = Text.tail(shown, maxW, BODY, false);
        float tw = Text.draw(visible, fx + 5, cy - Text.height(BODY) / 2, BODY, T.text, false);
        if (editing && (System.nanoTime() / 500_000_000L) % 2 == 0) {
            Paint.rect(fx + 5 + tw + 0.5f, cy - 4, Math.max(Paint.pixel, 0.6f), 8, T.text);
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
    /** The URL box of a list of the player's own sources is focused: Enter adds what's typed. */
    private boolean focusedAdd;
    /** Why the last URL wasn't added, shown in its box for a few seconds. */
    private String addError, addErrorId;
    private long addErrorAt;

    /** A list of the player's own sources: a box to paste a URL into; Enter adds it (its row then shows below). */
    private void drawUrlField(MenuModel.Page page, String id, Setting<?> s, float right, float cy, float fw, boolean clickable) {
        float fh = 13, fx = right - fw;
        boolean editing = id.equals(focused);
        Paint.round(fx, cy - fh / 2, fw, fh, R_CTRL, T.ctrl);
        int edge = editing ? T.accent : T.ctrlBorder != 0 ? T.ctrlBorder : T.track;
        Paint.ring(fx, cy - fh / 2, fw, fh, R_CTRL, editing ? 0.75f : Math.max(Paint.pixel, 0.5f), edge);
        boolean error = id.equals(addErrorId) && System.currentTimeMillis() - addErrorAt < 5000;
        String shown;
        int color = T.text;
        if (editing && typed.length() > 0) {
            shown = Text.tail(typed.toString(), fw - 10, BODY, false);
        } else if (error) {
            shown = Text.fit(addError, fw - 10, BODY, false);
            color = T.bad;
        } else {
            shown = Text.fit(editing ? "Paste a URL (Ctrl+V), then Enter" : "+ Add source: click and paste a URL", fw - 10, BODY, false);
            color = T.faint;
        }
        float tw = Text.draw(shown, fx + 5, cy - Text.height(BODY) / 2, BODY, color, false);
        if (editing && typed.length() > 0 && (System.nanoTime() / 500_000_000L) % 2 == 0) {
            Paint.rect(fx + 5 + tw + 0.5f, cy - 4, Math.max(Paint.pixel, 0.6f), 8, T.text);
        }
        if (clickable) hit(id, fx, cy - fh / 2, fw, fh, () -> {
            if (!id.equals(focused)) {
                commitText();
                focused = id;
                focusedSetting = s;
                focusedAdd = true;
                focusedPage = page;
                typed.setLength(0);
                addErrorId = null;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private void commitText() {
        if (focused == null) return;
        if (focusedSource != null) {   // a key: saved only when something was typed or pasted
            String id = focusedSource;
            MenuModel.Page p = focusedPage;
            String key = typed.toString().trim();
            focused = focusedSource = null;
            focusedPage = null;
            typed.setLength(0);
            if (!key.isEmpty() && p != null) p.setKey(id, key);
            return;
        }
        if (focusedAdd) {   // a URL for a list of the player's own sources
            String id = focused, url = typed.toString().trim();
            Setting<?> list = focusedSetting;
            MenuModel.Page p = focusedPage;
            focused = null;
            focusedSetting = null;
            focusedPage = null;
            focusedAdd = false;
            typed.setLength(0);
            if (url.isEmpty() || list == null || p == null) return;
            try {
                p.addSource(list.key(), url);
            } catch (RuntimeException e) {
                addError = e.getMessage() == null ? "Couldn't add it" : Character.toUpperCase(e.getMessage().charAt(0)) + e.getMessage().substring(1);
                addErrorId = id;
                addErrorAt = System.currentTimeMillis();
            }
            return;
        }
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
        if (waiting) Paint.round(right - bw, cy - 6.5f, bw, 13, R_CTRL, T.accent);
        else control(right - bw, cy - 6.5f, bw, 13, hover(right - bw, cy - 6.5f, bw, 13) ? T.ctrlHover : T.ctrl);
        Text.draw(label, right - bw + (bw - Text.width(label, BODY, false)) / 2, cy - Text.height(BODY) / 2, BODY,
                waiting ? T.accentText : T.text, waiting);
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
        Paint.round(sx, cy - sh / 2, sw, sh, 3.5f, argb | 0xFF000000);
        Paint.ring(sx, cy - sh / 2, sw, sh, 3.5f, Math.max(Paint.pixel, 0.5f), T.light ? 0x33000000 : 0x40FFFFFF);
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
        if (T.shadow != 0) Paint.shadow(px, py, pw, ph, R_CTRL, 6, 1, T.shadow);
        Paint.round(px, py, pw, ph, R_CTRL, T.light ? 0xFFFFFFFF : 0xFF0E0C14);
        if (T.border != 0) Paint.ring(px, py, pw, ph, R_CTRL, Math.max(Paint.pixel, 0.5f), T.border);
        Setting<Integer> s = (Setting<Integer>) paletteSetting;
        int alphaBits = s.get() & 0xFF000000;
        for (int i = 0; i < PALETTE.length; i++) {
            float cx = px + 3 + (i % cols) * cell, cy = py + 3 + (i / cols) * cell;
            int c = PALETTE[i];
            boolean cur = (s.get() & 0xFFFFFF) == (c & 0xFFFFFF);
            if (cur) Paint.round(cx, cy, cell, cell, 3, T.accent);
            Paint.round(cx + 1.5f, cy + 1.5f, cell - 3, cell - 3, 2, c);
            int pick = alphaBits == 0 ? c : (alphaBits | (c & 0xFFFFFF));
            hit(colorOpen + "#" + Integer.toHexString(c), cx, cy, cell, cell, () -> {
                s.set(pick);
                colorOpen = null;
            });
        }
    }

    // ------------------------------------------------------------------ input

    @Override
    public void mouseClicked(int x, int y, int button) {
        mouseX = x;
        mouseY = y;
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            if (!h.contains(x, y)) continue;
            if (h.body && (y < bodyTop || y >= bodyBottom)) continue;   // scrolled out of view
            if (!(h.id.equals(focused))) commitText();
            if (!h.id.startsWith(SEARCH_ID)) searchFocused = false;
            if (!h.id.startsWith(String.valueOf(colorOpen))) colorOpen = null;
            if (!h.id.startsWith(String.valueOf(listOpen))) listOpen = null;
            if (!h.id.startsWith(String.valueOf(addOpen))) closeAdd();
            if (!h.id.equals(capturing)) capturing = null;   // clicked elsewhere: stop waiting for a key
            if (button == 1) {
                Runnable back = prevChoice.get(h.id);
                if (back != null) back.run();
                return;
            }
            if (button != 0) return;
            if (h.slider != null) {
                dragging = h;
                slide(h, x);
            } else if (h.column != null) {
                colDrag = h.column;
                colDrag.start = colDrag.mx = x;
                colDrag.grab = x - colDrag.colX;
            } else if (h.click != null) {
                h.click.run();
            }
            return;
        }
        commitText();
        colorOpen = listOpen = null;
        closeAdd();
        capturing = null;
    }

    @Override
    public void mouseDragged(int x, int y, int button) {
        if (dragging != null) slide(dragging, x);
        if (colDrag != null) {
            if (Math.abs(x - colDrag.start) > 2) colDrag.moved = true;
            colDrag.mx = x;
        }
    }

    @Override
    public void mouseReleased(int x, int y, int button) {
        dragging = null;
        ColDrag d = colDrag;
        colDrag = null;
        if (d == null || !d.moved) return;
        @SuppressWarnings("unchecked") List<String> next = new ArrayList<>((List<String>) d.setting.get());
        if (!next.remove(d.opt)) return;
        next.add(Math.min(d.target(), next.size()), d.opt);
        d.page.setText(d.setting.key(), String.join(",", next));
    }

    @Override
    public void scrolled(int dir) {
        if (navMax > 0 && mouseX >= navX && mouseX <= navX + navW && mouseY >= navTop && mouseY <= navBottom) {
            navScroll = clamp(navScroll - dir * 17, 0, navMax);
            return;
        }
        if (mouseX >= bodyX && mouseX <= bodyX + bodyW && mouseY >= bodyTop && mouseY <= bodyBottom) {
            scroll = clamp(scroll - dir * 20, 0, maxScroll);
            colorOpen = listOpen = null;
            closeAdd();
        }
    }

    @SuppressWarnings("unchecked")
    @Override
    public void keyTyped(char c, int key) {
        if (Keys.repeated() && !searchFocused && focused == null) return;   // held keys repeat only while typing
        if (capturing != null) {
            if (key == 0) return;                        // AltGr, dead keys: not a key to bind
            Setting<Integer> s = (Setting<Integer>) capturingSetting;
            capturing = null;
            if (key == 1) return;                        // Escape: cancel
            s.set(key == 14 || key == 211 ? 0 : key);   // Backspace / Delete: no key
            return;
        }
        if (searchFocused) {
            if (key == 1) {                              // Escape: clear the search
                clearSearch();
            } else if (key == 28 || key == 156 || key == 15) {
                searchFocused = false;
            } else if (c == 22 || (key == 47 && ctrlDown())) {
                for (char ch : clipboard().toCharArray()) if (ch >= 32 && ch != 127 && search.length() < 60) search.append(ch);
                scroll = 0;
            } else if (key == 14) {
                if (search.length() > 0) search.setLength(search.length() - 1);
                scroll = 0;
            } else if (c >= 32 && c != 127 && search.length() < 60) {
                search.append(c);
                scroll = 0;
            }
            return;
        }
        if (focused != null) {
            if (key == 1) {                              // Escape: undo the edit
                focused = null;
                focusedSetting = null;
                focusedSource = null;
                focusedPage = null;
                focusedAdd = false;
                typed.setLength(0);
            } else if (key == 28 || key == 156 || key == 15) {
                commitText();
            } else if (c == 22 || (key == 47 && ctrlDown())) {   // Ctrl+V
                for (char ch : clipboard().toCharArray()) {
                    if (ch >= 32 && ch != 127 && typed.length() < 256) typed.append(ch);
                }
            } else if (key == 14) {
                if (typed.length() > 0) typed.setLength(typed.length() - 1);
            } else if (c >= 32 && c != 127 && typed.length() < 256) {
                typed.append(c);
            }
            return;
        }
        if (key == 1 && listOpen != null) {             // Escape: an open list first
            listOpen = null;
            return;
        }
        if (key == 1 && addOpen != null) {
            closeAdd();
            return;
        }
        if (key == 1 && searching()) {                  // Escape: the search first, then the menu
            clearSearch();
            return;
        }
        if (key == 1 || (key != 0 && key == model.menuKey())) {
            close();
            return;
        }
        boolean catalog = "Drawer".equals(model.layout()) && drawerCatalog;   // no search box there
        if (!catalog && c > 32 && c != 127 && !Character.isISOControl(c)) {   // typing anywhere starts a search
            commitText();
            searchFocused = true;
            search.append(c);
            scroll = 0;
            return;
        }
        if ((key == 200 || key == 208) && "Drawer".equals(model.layout())) {
            if (drawerCatalog) return;
            List<String> ids = new ArrayList<>();
            for (MenuModel.Page p : model.pages()) if (!MenuModel.CATALOG.equals(p.id())) ids.add(p.id());
            int i = ids.indexOf(expanded);
            int j = i < 0 ? 0 : Math.max(0, Math.min(ids.size() - 1, i + (key == 200 ? -1 : 1)));
            if (!ids.isEmpty()) {
                commitText();
                expanded = ids.get(j);
                capturing = colorOpen = null;
            }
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
