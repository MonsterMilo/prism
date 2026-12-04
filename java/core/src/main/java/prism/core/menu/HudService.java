package prism.core.menu;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.hud.Anchor;
import prism.api.hud.Hud;
import prism.api.hud.HudElement;
import prism.api.hud.HudPiece;
import prism.core.config.ConfigFile;
import prism.core.game.Remap;

/**
 * Every HUD piece (Prism's and plugins'), where the player put each one, and drawing them after the
 * game's HUD. Places are saved in {@code config/prism.hud.json}, keyed {@code <plugin>/<piece>}, only for
 * pieces the player moved, resized or hid; the rest use their plugin's default. Client thread only,
 * except {@link #owned} and registering, which may run on a plugin's enable thread.
 */
public final class HudService {
    static final float MIN_SCALE = 0.5f, MAX_SCALE = 2.5f;
    /** How long a piece that threw stays off before it's tried again. */
    private static final long BROKEN_MS = 5000;

    private final ConfigFile file;
    private final Logger log;
    private final Supplier<String> theme;
    private final ScreenFactory screens;
    private final String mappings;
    private final Supplier<Object> minecraft;
    /** Saved places by key; kept for pieces that aren't loaded right now too. */
    private final Map<String, Place> places = new LinkedHashMap<>();
    private final Map<String, Element> elements = new LinkedHashMap<>();
    private final CanvasImpl canvas = new CanvasImpl();
    private HudEditor editor;
    private Field gameSettings, hideGui, debug;
    private boolean settingsMissing;

    public HudService(Path configDir, Supplier<String> theme, String mappings, Class<?> minecraftClass,
                      Supplier<Object> minecraft, Logger log) {
        this.minecraft = minecraft;
        this.file = new ConfigFile(configDir.resolve("prism.hud.json"));
        this.log = log;
        this.theme = theme;
        this.mappings = mappings;
        this.screens = new ScreenFactory(mappings, minecraftClass);
        load();
    }

    // ------------------------------------------------------------------ places

    /** Where a piece goes: its anchor, the distance in from it (GUI units), its scale and whether it shows. */
    static final class Place {
        Anchor anchor;
        float x, y, scale = 1;
        boolean shown = true;

        Place(Anchor anchor, float x, float y) {
            this.anchor = anchor;
            this.x = x;
            this.y = y;
        }

        Place copy() {
            Place p = new Place(anchor, x, y);
            p.scale = scale;
            p.shown = shown;
            return p;
        }
    }

    private synchronized void load() {
        try {
            for (Map.Entry<String, Object> e : file.read().entrySet()) {
                if (!(e.getValue() instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) e.getValue();
                Anchor a;
                try {
                    a = Anchor.valueOf(String.valueOf(m.get("anchor")));
                } catch (IllegalArgumentException x) {
                    continue;
                }
                Place p = new Place(a, num(m.get("x"), 0), num(m.get("y"), 0));
                p.scale = clampScale(num(m.get("scale"), 1));
                p.shown = !Boolean.FALSE.equals(m.get("shown"));
                places.put(e.getKey(), p);
            }
        } catch (IOException e) {
            log.warn("hud: " + e.getMessage());
        }
    }

    private static float num(Object o, float fallback) {
        return o instanceof Number && !Double.isNaN(((Number) o).doubleValue()) ? ((Number) o).floatValue() : fallback;
    }

    static float clampScale(float s) { return Math.max(MIN_SCALE, Math.min(MAX_SCALE, s)); }

    synchronized void save() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Place> e : places.entrySet()) {
            Place p = e.getValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("anchor", p.anchor.name());
            m.put("x", round(p.x));
            m.put("y", round(p.y));
            m.put("scale", round(p.scale));
            m.put("shown", p.shown);
            out.put(e.getKey(), m);
        }
        try {
            file.write(out);
        } catch (IOException e) {
            log.warn("hud: can't save: " + e.getMessage());
        }
    }

    private static double round(float f) { return Math.round(f * 100) / 100.0; }

    /** The piece's place: saved, or its default. Never null. */
    synchronized Place place(Element e) {
        Place p = places.get(e.key);
        return p != null ? p : e.defaults;
    }

    synchronized void setPlace(Element e, Place p) { places.put(e.key, p); }

    /** Back to the plugin's default. */
    synchronized void reset(Element e) { places.remove(e.key); }

    synchronized void resetAll() {
        for (Element e : elements.values()) places.remove(e.key);
    }

    // ------------------------------------------------------------------ pieces

    private static final boolean DEBUG_TEXT = Boolean.getBoolean("prism.menu.debug");

    final class Element implements HudElement {
        final String key, owner, id, label;
        final Place defaults;
        final HudPiece piece;
        final Logger pieceLog;
        private long brokenUntil, lastLog;

        Element(String owner, String id, String label, Place defaults, HudPiece piece, Logger pieceLog) {
            this.key = owner + "/" + id;
            this.owner = owner;
            this.id = id;
            this.label = label;
            this.defaults = defaults;
            this.piece = piece;
            this.pieceLog = pieceLog;
        }

        @Override public String id() { return id; }
        @Override public String label() { return label; }
        @Override public boolean shown() { return place(this).shown; }
        @Override public float scale() { return place(this).scale; }

        @Override
        public void remove() {
            synchronized (HudService.this) {
                if (elements.get(key) == this) elements.remove(key);
            }
        }

        boolean broken() { return System.currentTimeMillis() < brokenUntil; }

        /** The piece threw: off for a few seconds, logged at most every 30 s. */
        void failed(String what, Throwable t) {
            long now = System.currentTimeMillis();
            brokenUntil = now + BROKEN_MS;
            if (now - lastLog > 30_000) {
                lastLog = now;
                pieceLog.error("HUD piece \"" + label + "\": " + what + " failed", t);
            }
        }

        /** The piece's size, then at its scale ({w, h, scaled w, scaled h}), or null when it shows nothing. Inside {@link Paint#begin}. */
        float[] size(boolean example) {
            if (broken()) return null;
            try {
                float s = place(this).scale;
                canvas.place(0, 0, s, 1, Theme.named(theme.get()));
                float w = piece.width(canvas, example), h = piece.height(canvas, example);
                if (!(w > 0) || !(h > 0)) return null;
                return new float[] {w, h, w * s, h * s};
            } catch (Throwable t) {
                failed("measuring", t);
                return null;
            }
        }

        /** Tests: the piece's text, logged when it changes ({@code -Dprism.menu.debug=true}). */
        private String shownText = "";

        /** Draws it with its top left at (x, y). */
        void draw(float x, float y, float fade, boolean example) {
            canvas.place(x, y, place(this).scale, fade, Theme.named(theme.get()));
            if (DEBUG_TEXT) canvas.record = new StringBuilder();
            try {
                piece.draw(canvas, example);
            } catch (Throwable t) {
                failed("drawing", t);
            } finally {
                canvas.done();
                if (DEBUG_TEXT && canvas.record != null) {
                    String text = canvas.record.toString();
                    canvas.record = null;
                    if (!text.equals(shownText) && !example) {
                        shownText = text;
                        pieceLog.info("hud " + label + ": " + text);
                    }
                }
            }
        }
    }

    /** Where a piece of scaled size (w, h) goes on a W x H screen, kept on screen: {left, top}. */
    static float[] position(Place p, float w, float h, float W, float H) {
        float fx = p.anchor.fx(), fy = p.anchor.fy();
        float x = fx == 0 ? p.x : fx == 1 ? W - p.x - w : W / 2 + p.x - w / 2;
        float y = fy == 0 ? p.y : fy == 1 ? H - p.y - h : H / 2 + p.y - h / 2;
        x = Math.max(0, Math.min(W - w, x));
        y = Math.max(0, Math.min(H - h, y));
        return new float[] {x, y};
    }

    /** The place for a piece of scaled size (w, h) dropped with its top left at (x, y): anchored to the nearest third of the screen. */
    static Place placeAt(float x, float y, float w, float h, float W, float H, float scale, boolean shown) {
        float cx = x + w / 2, cy = y + h / 2;
        int col = cx < W / 3 ? 0 : cx > W * 2 / 3 ? 2 : 1;
        int row = cy < H / 3 ? 0 : cy > H * 2 / 3 ? 2 : 1;
        float px = col == 0 ? x : col == 2 ? W - x - w : x + w / 2 - W / 2;
        float py = row == 0 ? y : row == 2 ? H - y - h : y + h / 2 - H / 2;
        Place p = new Place(Anchor.values()[row * 3 + col], Math.round(px * 2) / 2f, Math.round(py * 2) / 2f);
        p.scale = scale;
        p.shown = shown;
        return p;
    }

    /** The pieces, in the order they were added. */
    synchronized List<Element> elements() { return new ArrayList<>(elements.values()); }

    /** A plugin's (or Prism's own) view: what it adds goes when {@link Owned#close} runs. */
    public Owned owned(String owner, Logger pieceLog) { return new Owned(owner, pieceLog); }

    public final class Owned implements Hud {
        private final String owner;
        private final Logger pieceLog;
        private final List<Element> mine = new ArrayList<>();
        private boolean closed;

        Owned(String owner, Logger pieceLog) {
            this.owner = owner;
            this.pieceLog = pieceLog;
        }

        @Override
        public HudElement add(String id, String label, Anchor anchor, float x, float y, HudPiece piece) {
            if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_.-]*")) throw new IllegalArgumentException("bad HUD piece id: " + id);
            if (piece == null) throw new IllegalArgumentException("piece is null");
            Element e = new Element(owner, id, label == null || label.isEmpty() ? id : label,
                    new Place(anchor == null ? Anchor.TOP_LEFT : anchor, x, y), piece, pieceLog);
            synchronized (HudService.this) {
                if (closed) throw new IllegalStateException("plugin is disabled");
                elements.put(e.key, e);
                mine.add(e);
            }
            return e;
        }

        @Override
        public void openEditor() { HudService.this.openEditorLater(); }

        public void close() {
            synchronized (HudService.this) {
                closed = true;
                for (Element e : mine) e.remove();
                mine.clear();
            }
        }
    }

    // ------------------------------------------------------------------ drawing

    /** After the game's HUD, every frame (client thread). */
    public void drawOverlay(int width, int height) {
        Paint.warmText(width);
        if (width <= 0 || height <= 0 || editorOpen() || hidden()) return;
        List<Element> list = elements();
        if (list.isEmpty()) return;
        boolean any = false;
        for (Element e : list) any |= place(e).shown && !e.broken();
        if (!any) return;
        Paint.begin(width);
        try {
            for (Element e : list) {
                if (!place(e).shown) continue;
                float[] s = e.size(false);
                if (s == null) continue;
                float[] at = position(place(e), s[2], s[3], width, height);
                e.draw(at[0], at[1], 1, false);
            }
        } finally {
            Paint.end();
        }
    }

    /** F1 (HUD hidden) or F3 (debug screen) is on. */
    private boolean hidden() {
        if (settingsMissing) return false;
        try {
            Object mc = minecraft.get();
            if (gameSettings == null) {
                gameSettings = mc.getClass().getDeclaredField(Remap.member(mappings, "gameSettings", "field_71474_y"));
                gameSettings.setAccessible(true);
                Class<?> gs = gameSettings.getType();
                hideGui = gs.getDeclaredField(Remap.member(mappings, "hideGUI", "field_74319_N"));
                debug = gs.getDeclaredField(Remap.member(mappings, "showDebugInfo", "field_74330_P"));
                hideGui.setAccessible(true);
                debug.setAccessible(true);
            }
            Object gs = gameSettings.get(mc);
            return hideGui.getBoolean(gs) || debug.getBoolean(gs);
        } catch (Throwable t) {
            settingsMissing = true;
            log.warn("hud: can't read F1/F3 (" + t + "); pieces always show");
            return false;
        }
    }

    // ------------------------------------------------------------------ the editor

    private volatile Runnable opener;

    /** How the editor gets opened on the client thread (set by the core). */
    public void opener(Runnable r) { opener = r; }

    public void openEditorLater() {
        Runnable r = opener;
        if (r != null) r.run();
    }

    /** Opens the HUD editor now (client thread). */
    public void openEditor(Object minecraft) throws Exception {
        screens.init();
        if (editor == null) editor = new HudEditor(this, screens, theme, log);
        editor.open(minecraft);
    }

    boolean editorOpen() { return editor != null && MenuBridge.attached() == editor; }

    /** Closes the editor and any plugin's window if open (Prism is stopping). */
    public void closeEditor(Object minecraft) {
        if (editor != null && editorOpen()) editor.close(minecraft);
        if (panels != null && panels.showing()) panels.close(minecraft);
    }

    // ------------------------------------------------------------------ plugins' windows

    private PanelScreen panels;
    private volatile java.util.function.Consumer<Runnable> later;

    /** How windows get opened and closed on the client thread, a tick later (set by the core). */
    public void later(java.util.function.Consumer<Runnable> r) { later = r; }

    /** A plugin's window: one at a time per plugin. */
    public prism.api.screen.Screens screens(String owner) {
        return new prism.api.screen.Screens() {
            private volatile prism.api.screen.Panel mine;

            @Override
            public void open(prism.api.screen.Panel panel) {
                if (panel == null) throw new IllegalArgumentException("panel is null");
                mine = panel;
                run(() -> {
                    try {
                        if (panels == null) {
                            screens.init();
                            panels = new PanelScreen(screens, theme, log);
                        }
                        if (mine == panel) panels.open(minecraft.get(), panel);
                    } catch (Throwable t) {
                        log.error(owner + "'s window failed to open", t);
                    }
                });
            }

            @Override
            public void close() {
                prism.api.screen.Panel p = mine;
                mine = null;
                if (p != null) run(() -> {
                    if (panels != null && panels.showing() && panels.panel() == p) panels.close(minecraft.get());
                });
            }
        };
    }

    private void run(Runnable r) {
        java.util.function.Consumer<Runnable> l = later;
        if (l != null) l.accept(r);
    }
}
