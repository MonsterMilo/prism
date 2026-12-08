package prism.core.menu;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.lwjgl.opengl.GL11;

/**
 * Smooth text for the menu: Inter, rasterised by Java2D at the exact screen pixel size into a
 * texture (one per size and weight), so it stays sharp at every GUI scale. Supports {@code §}
 * colour codes. Characters 32-255, plus the symbols in {@link #EXTRA} (Hypixel's stars and such).
 */
final class Text {
    private Text() {}

    private static final int FIRST = 32, LAST = 255;
    /** Symbols past Latin-1, drawn in the atlas's unused slots from 128 (a system font draws them if Inter can't). */
    private static final String EXTRA = "\u272B\u272A\u269D\u2605\u2764\u2714\u2716\u2654\u25C6\u203A\u2725";
    private static final int EXTRA_SLOT = 128;
    private static final int[] MC_COLORS = {
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
        0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
    };

    private static Font medium, semibold;
    /** Built atlases, least recently used first; old ones go (with their texture) so resizing HUD pieces doesn't pile them up. */
    private static final Map<Integer, Atlas> atlases = new LinkedHashMap<Integer, Atlas>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Atlas> eldest) {
            if (size() <= 40) return false;
            GL11.glDeleteTextures(eldest.getValue().texture);   // atlas() runs on the render thread
            return true;
        }
    };

    private static final class Atlas {
        int texture, size;
        float ascent, height;   // in screen pixels
        final float[] advance = new float[LAST + 1];
        final int[] gx = new int[LAST + 1], gy = new int[LAST + 1], gw = new int[LAST + 1], gh = new int[LAST + 1];
        int texW, texH, pad;
        ByteBuffer pixels;   // until uploaded
    }

    private static synchronized void loadFonts() {
        if (medium != null) return;
        medium = load("/prism/fonts/Inter-Medium.ttf");
        semibold = load("/prism/fonts/Inter-SemiBold.ttf");
    }

    private static Font load(String path) {
        try (InputStream in = Text.class.getResourceAsStream(path)) {
            if (in != null) return Font.createFont(Font.TRUETYPE_FONT, in);
        } catch (Exception ignored) {
        }
        return new Font(Font.SANS_SERIF, Font.PLAIN, 12);
    }

    private static int px(float sizeGui, float scale) { return Math.max(6, Math.round(sizeGui * scale)); }

    private static Atlas atlas(float sizeGui, boolean bold) {
        int px = px(sizeGui, Paint.scale);
        int key = px * 2 + (bold ? 1 : 0);
        Atlas a = atlases.get(key);
        if (a == null) {
            a = ready.remove(key);
            if (a == null) a = raster(px, bold);
            upload(a);
            atlases.put(key, a);
        }
        return a;
    }

    /** Atlases drawn ahead by {@link #warm}, waiting for their texture (by key). */
    private static final Map<Integer, Atlas> ready = new ConcurrentHashMap<>();
    private static volatile float warmScale = -1;
    /** The menu's text sizes (GUI units), drawn ahead so its first open doesn't stall. */
    private static final float[] WARM_SIZES = {Menu.SMALL, Menu.SMALL + 0.6f, Menu.BODY, 9.5f, Menu.TITLE};

    /**
     * Gets text ready off the client thread: the fonts (slow the first time, more so on Windows),
     * then the menu's sizes at this scale. Does nothing when the scale hasn't changed.
     */
    static void warm(float scale) {
        if (scale <= 0 || scale == warmScale) return;
        warmScale = scale;
        ready.clear();
        Thread t = new Thread(() -> {
            try {
                for (float size : WARM_SIZES) {
                    for (boolean bold : new boolean[] {false, true}) {
                        if (warmScale != scale) return;   // the scale changed: a newer warm-up takes over
                        int px = px(size, scale);
                        ready.putIfAbsent(px * 2 + (bold ? 1 : 0), raster(px, bold));
                    }
                }
                Icons.warm();
            } catch (Throwable ignored) {
                // drawn on first use instead
            }
        }, "Prism text");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** The glyphs and their pixels (any thread); {@link #upload} makes the texture. */
    private static Atlas raster(int px, boolean bold) {
        loadFonts();
        Font font = (bold ? semibold : medium).deriveFont((float) px);
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D pg = probe.createGraphics();
        hints(pg);
        pg.setFont(font);
        FontMetrics fm = pg.getFontMetrics();
        Atlas a = new Atlas();
        a.size = px;
        a.ascent = fm.getAscent();
        a.height = fm.getAscent() + fm.getDescent();
        a.pad = 2;
        int cellH = fm.getAscent() + fm.getDescent() + a.pad * 2;
        int texW = 512, x = 0, y = 0;
        Font symbols = symbolFont(font, px);
        FontMetrics sm = pg.getFontMetrics(symbols);
        for (int c = FIRST; c <= LAST; c++) {
            boolean extra = c >= EXTRA_SLOT && c < EXTRA_SLOT + EXTRA.length();
            if (c >= 127 && c < 160 && !extra) continue;
            String glyph = extra ? String.valueOf(EXTRA.charAt(c - EXTRA_SLOT)) : String.valueOf((char) c);
            FontMetrics m = extra ? sm : fm;
            int w = (int) Math.ceil(m.getStringBounds(glyph, pg).getWidth()) + a.pad * 2;
            if (x + w > texW) {
                x = 0;
                y += cellH;
            }
            a.gx[c] = x;
            a.gy[c] = y;
            a.gw[c] = w;
            a.gh[c] = cellH;
            a.advance[c] = (float) m.getStringBounds(glyph, pg).getWidth();
            x += w;
        }
        pg.dispose();
        int texH = 1;
        while (texH < y + cellH) texH <<= 1;
        a.texW = texW;
        a.texH = texH;
        BufferedImage img = new BufferedImage(texW, texH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        hints(g);
        g.setFont(font);
        g.setColor(Color.WHITE);
        for (int c = FIRST; c <= LAST; c++) {
            if (a.gw[c] == 0) continue;
            boolean extra = c >= EXTRA_SLOT && c < EXTRA_SLOT + EXTRA.length();
            g.setFont(extra ? symbols : font);
            g.drawString(extra ? String.valueOf(EXTRA.charAt(c - EXTRA_SLOT)) : String.valueOf((char) c), a.gx[c] + a.pad, a.gy[c] + a.pad + fm.getAscent());
        }
        g.dispose();
        int[] argb = img.getRGB(0, 0, texW, texH, null, 0, texW);
        ByteBuffer buf = ByteBuffer.allocateDirect(texW * texH * 4).order(ByteOrder.nativeOrder());
        for (int p : argb) {
            buf.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) (p >>> 24));
        }
        buf.flip();
        a.pixels = buf;
        return a;
    }

    /** Makes the atlas's texture (client thread). */
    private static void upload(Atlas a) {
        ByteBuffer buf = a.pixels;
        int texW = a.texW, texH = a.texH;
        a.pixels = null;
        a.texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, a.texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        // pixel store is client state (glPushAttrib doesn't cover it); the game relies on its own value
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, texW, texH, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glPopClientAttrib();
    }

    /** Inter if it has all the symbols, else the first system font that does. */
    private static Font symbolFont(Font inter, int px) {
        String family = symbolFamily(inter);
        return family == null ? inter : new Font(family, Font.PLAIN, px);
    }

    /** "" until looked up; null means Inter (looking through the system's fonts is slow, so once). */
    private static volatile String symbolFamily = "";

    private static String symbolFamily(Font inter) {
        String f = symbolFamily;
        if (!"".equals(f)) return f;
        String found = null;
        if (inter.canDisplayUpTo(EXTRA) >= 0) {
            for (String name : new String[] {"Segoe UI Symbol", "DejaVu Sans", "Noto Sans Symbols2", "Dialog"}) {
                if (new Font(name, Font.PLAIN, 12).canDisplayUpTo(EXTRA) < 0) {
                    found = name;
                    break;
                }
            }
        }
        symbolFamily = found;
        return found;
    }

    private static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    }

    /** Common characters past Latin-1 (the font atlas) as their closest Latin-1 text. */
    static String plain(String s) {
        boolean wide = false;
        for (int i = 0; i < s.length() && !wide; i++) wide = s.charAt(i) > LAST;
        if (!wide) return s;
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\u2026': sb.append("..."); break;
                case '\u2013': case '\u2014': case '\u2212': sb.append('-'); break;
                case '\u2018': case '\u2019': sb.append('\''); break;
                case '\u201C': case '\u201D': sb.append('"'); break;
                case '\u2022': sb.append('\u00B7'); break;
                case '\u2192': sb.append("->"); break;
                default:
                    int x = EXTRA.indexOf(c);
                    sb.append(x >= 0 ? (char) (EXTRA_SLOT + x) : c);
            }
        }
        return sb.toString();
    }

    /** Width in GUI units, ignoring colour codes. */
    static float width(String s, float size, boolean bold) {
        s = plain(s);
        Atlas a = atlas(size, bold);
        float w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length()) {
                i++;
                continue;
            }
            if (c <= LAST && a.gw[c] > 0) w += a.advance[c];
            else w += a.advance['?'];
        }
        return w / Paint.scale;
    }

    /** Line height in GUI units. */
    static float height(float size) { return atlas(size, false).height / Paint.scale; }

    /** Cuts the text to fit, adding "..." if it had to. Linear in the text's length. */
    static String fit(String s, float maxWidth, float size, boolean bold) {
        if (width(s, size, bold) <= maxWidth) return s;
        s = plain(s);
        String dots = "...";
        Atlas a = atlas(size, bold);
        float room = (maxWidth - width(dots, size, bold)) * Paint.scale;
        float w = 0;
        int end = 0;
        while (end < s.length()) {
            char c = s.charAt(end);
            if (c == '§' && end + 1 < s.length()) {   // colour code: no width, never split
                end += 2;
                continue;
            }
            float cw = advance(a, c);
            if (w + cw > room) break;
            w += cw;
            end++;
        }
        return end == 0 ? dots : symbols(s.substring(0, end)) + dots;
    }

    /** The end of the text that fits in maxWidth (a text field scrolled to its end). Linear. */
    /** Splits the text into lines no wider than {@code maxWidth}, at spaces. */
    static java.util.List<String> wrap(String s, float maxWidth, float size, boolean bold) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            String next = line.length() == 0 ? word : line + " " + word;
            if (line.length() > 0 && width(next, size, bold) > maxWidth) {
                out.add(line.toString());
                line.setLength(0);
                line.append(word);
            } else {
                line.setLength(0);
                line.append(next);
            }
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    static String tail(String s, float maxWidth, float size, boolean bold) {
        s = plain(s);
        Atlas a = atlas(size, bold);
        float room = maxWidth * Paint.scale;
        float w = 0;
        int start = s.length();
        while (start > 0) {
            float cw = advance(a, s.charAt(start - 1));
            if (w + cw > room) break;
            w += cw;
            start--;
        }
        return symbols(s.substring(start));
    }

    /** {@link #plain}'s slot characters back to the symbols they stand for (text handed back to callers). */
    private static String symbols(String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= EXTRA_SLOT && c < EXTRA_SLOT + EXTRA.length()) {
                if (out == null) out = new StringBuilder(s.substring(0, i));
                out.append(EXTRA.charAt(c - EXTRA_SLOT));
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? s : out.toString();
    }

    private static float advance(Atlas a, char c) {
        return c <= LAST && a.gw[c] > 0 ? a.advance[c] : a.advance['?'];
    }

    /** Draws with the top of the line at y. Returns the width drawn (GUI units). */
    static float draw(String s, float x, float y, float size, int argb, boolean bold) {
        s = plain(s);
        Atlas a = atlas(size, bold);
        float sc = Paint.scale;
        float px = Math.round(x * sc), py = Math.round(y * sc);
        float startX = px;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, a.texture);
        int color = argb;
        setColor(color);
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length()) {
                char code = Character.toLowerCase(s.charAt(++i));
                int idx = "0123456789abcdef".indexOf(code);
                if (idx >= 0) color = (argb & 0xFF000000) | MC_COLORS[idx];
                else if (code == 'r') color = argb;
                setColor(color);
                continue;
            }
            if (c > LAST || a.gw[c] == 0) c = '?';
            float gx = px - a.pad, gy = py - a.pad;
            float w = a.gw[c], h = a.gh[c];
            float u0 = a.gx[c] / (float) a.texW, v0 = a.gy[c] / (float) a.texH;
            float u1 = (a.gx[c] + w) / a.texW, v1 = (a.gy[c] + h) / a.texH;
            GL11.glTexCoord2f(u0, v0);
            GL11.glVertex2f(gx / sc, gy / sc);
            GL11.glTexCoord2f(u0, v1);
            GL11.glVertex2f(gx / sc, (gy + h) / sc);
            GL11.glTexCoord2f(u1, v1);
            GL11.glVertex2f((gx + w) / sc, (gy + h) / sc);
            GL11.glTexCoord2f(u1, v0);
            GL11.glVertex2f((gx + w) / sc, gy / sc);
            px += a.advance[c];
        }
        GL11.glEnd();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        return (px - startX) / sc;
    }

    private static void setColor(int argb) {
        GL11.glColor4f(((argb >> 16) & 255) / 255f, ((argb >> 8) & 255) / 255f, (argb & 255) / 255f,
                ((argb >>> 24) & 255) / 255f * Paint.fade);
    }

    /** Frees the textures (on the client thread, when Prism unloads). */
    static synchronized void dispose() {
        warmScale = Float.NaN;   // stops a warm-up still running
        ready.clear();
        for (Atlas a : atlases.values()) GL11.glDeleteTextures(a.texture);
        atlases.clear();
    }
}
