package prism.core.menu;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.opengl.GL11;

/**
 * Small line icons for the menu's sidebar, about 10 GUI units across, from prism/icons.txt (the desktop
 * app draws the same file). Each is drawn smooth with Java2D at the screen's real pixel size into a white
 * texture (like {@link Text}'s glyphs), then tinted. A plugin's own PNG goes the same way (its alpha).
 */
final class Icons {
    private Icons() {}

    /** Half the drawn area in GUI units (shapes reach about 4.8 from the centre, plus the stroke). */
    private static final float HALF = 5.6f;
    private static final BasicStroke LINE = new BasicStroke(1.15f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

    private static final class Tex {
        int id, size;
    }

    /** Built icons by page and pixel size, least recently used first (old ones go with their texture). */
    private static final Map<String, Tex> built = new LinkedHashMap<String, Tex>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Tex> eldest) {
            if (size() <= 48) return false;
            GL11.glDeleteTextures(eldest.getValue().id);   // draw() runs on the render thread
            return true;
        }
    };

    /** A page's icon, centred on (cx, cy): its picture, its named icon, or the usual one for the page. */
    static void draw(MenuModel.Page page, float cx, float cy, int argb) {
        java.awt.image.BufferedImage img = page.iconImage();
        if (img != null) {
            draw("img:" + System.identityHashCode(img), img, cx, cy, argb);
            return;
        }
        String name = page.icon();
        draw(name != null && SET.containsKey(name) ? name : kind(page.id()), null, cx, cy, argb);
    }

    private static void draw(String kind, java.awt.image.BufferedImage img, float cx, float cy, int argb) {
        float sc = Paint.scale;
        int size = Math.max(8, (int) Math.ceil(HALF * 2 * sc / 2) * 2);   // even, so the centre lands on a pixel edge
        String key = kind + "@" + size;
        Tex t = built.get(key);
        if (t == null) {
            t = build(kind, img, size, sc);
            built.put(key, t);
        }
        float x = (Math.round(cx * sc) - size / 2) / sc, y = (Math.round(cy * sc) - size / 2) / sc, s = size / sc;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t.id);
        GL11.glColor4f(((argb >> 16) & 255) / 255f, ((argb >> 8) & 255) / 255f, (argb & 255) / 255f,
                ((argb >>> 24) & 255) / 255f * Paint.fade);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0);
        GL11.glVertex2f(x, y);
        GL11.glTexCoord2f(0, 1);
        GL11.glVertex2f(x, y + s);
        GL11.glTexCoord2f(1, 1);
        GL11.glVertex2f(x + s, y + s);
        GL11.glTexCoord2f(1, 0);
        GL11.glVertex2f(x + s, y);
        GL11.glEnd();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    /** Frees the textures (client thread, when Prism unloads). */
    static void dispose() {
        for (Tex t : built.values()) GL11.glDeleteTextures(t.id);
        built.clear();
    }

    /** Prism's own pages (plugins name theirs with icon= in plugin.properties). */
    private static String kind(String page) {
        switch (page) {
            case "prism": return "gear";
            case MenuModel.SOURCES: return "key";
            case MenuModel.CATALOG: return "plus";
            default: return "block";
        }
    }

    /** Draws an icon once off the client thread, so Java2D's shape drawing is set up before the menu opens. */
    static void warm() {
        BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.translate(16, 16);
        g.scale(2, 2);
        g.setStroke(LINE);
        shape("gear", g);
        g.dispose();
    }

    private static Tex build(String kind, BufferedImage picture, int size, float sc) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        if (picture != null) {
            picture(g, picture, size, sc);
        } else {
            g.translate(size / 2.0, size / 2.0);
            g.scale(sc, sc);
            g.setColor(Color.WHITE);
            g.setStroke(LINE);
            shape(kind, g);
        }
        g.dispose();
        int[] argb = img.getRGB(0, 0, size, size, null, 0, size);
        ByteBuffer buf = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.nativeOrder());
        for (int p : argb) buf.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) (p >>> 24));
        buf.flip();
        Tex t = new Tex();
        t.size = size;
        t.id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t.id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, size, size, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glPopClientAttrib();
        return t;
    }

    /**
     * A plugin's picture, the size a named icon's shapes take (its alpha only: it's tinted like the
     * others). Halved step by step on the way down, so small sizes stay smooth.
     */
    private static void picture(Graphics2D g, BufferedImage src, int size, float sc) {
        int box = Math.max(1, Math.round(9.6f * sc));   // named icons reach about 4.8 from the centre
        BufferedImage cur = src;
        int w = src.getWidth(), h = src.getHeight();
        float k = Math.min((float) box / w, (float) box / h);
        int tw = Math.max(1, Math.round(w * k)), th = Math.max(1, Math.round(h * k));
        while (w / 2 >= tw && h / 2 >= th) {
            w /= 2;
            h /= 2;
            BufferedImage half = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D hg = half.createGraphics();
            hg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            hg.drawImage(cur, 0, 0, w, h, null);
            hg.dispose();
            cur = half;
        }
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(cur, (size - tw) / 2, (size - th) / 2, tw, th, null);
    }

    // ------------------------------------------------------------------ the icon set (prism/icons.txt)

    /** One drawn part of an icon. */
    private static final class Part {
        final Shape shape;
        final boolean fill;

        Part(Shape shape, boolean fill) {
            this.shape = shape;
            this.fill = fill;
        }
    }

    /** Every icon in prism/icons.txt by name, in the file's order. */
    static final Map<String, List<Part>> SET = load();

    /** The names plugins can use in icon=. */
    static java.util.Set<String> names() { return java.util.Collections.unmodifiableSet(SET.keySet()); }

    private static Map<String, List<Part>> load() {
        Map<String, List<Part>> set = new LinkedHashMap<>();
        try (InputStream in = Icons.class.getResourceAsStream("/prism/icons.txt")) {
            if (in == null) throw new IOException("prism/icons.txt is missing");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            List<Part> cur = null;
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) {
                n++;
                if (line.trim().isEmpty() || line.trim().startsWith("#")) continue;
                if (!Character.isWhitespace(line.charAt(0))) {
                    cur = new ArrayList<>();
                    set.put(line.trim(), cur);
                } else if (cur != null) {
                    try {
                        cur.add(part(line.trim()));
                    } catch (RuntimeException e) {
                        throw new IOException("icons.txt line " + n + ": " + e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        return set;
    }

    /** One shape line of icons.txt. */
    static Part part(String line) {
        String[] w = line.split("\\s+", 2);
        String rest = w.length > 1 ? w[1] : "";
        switch (w[0]) {
            case "path": return new Part(path(rest), false);
            case "fill": return new Part(path(rest), true);
            default: break;
        }
        double[] a = numbers(rest);
        switch (w[0]) {
            case "circle": return new Part(circle(a[0], a[1], a[2]), false);
            case "dot": return new Part(circle(a[0], a[1], a[2]), true);
            case "rect": return new Part(new RoundRectangle2D.Double(a[0], a[1], a[2], a[3], a[4] * 2, a[4] * 2), false);
            case "box": return new Part(new RoundRectangle2D.Double(a[0], a[1], a[2], a[3], a[4] * 2, a[4] * 2), true);
            case "arc":   // icons.txt: degrees clockwise on screen; Arc2D: counterclockwise
                return new Part(new Arc2D.Double(a[0] - a[2], a[1] - a[2], a[2] * 2, a[2] * 2, -a[3], -(a[4] - a[3]), Arc2D.OPEN), false);
            default: throw new IllegalArgumentException("unknown shape '" + w[0] + "'");
        }
    }

    private static double[] numbers(String s) {
        String[] w = s.trim().split("\\s+");
        double[] out = new double[w.length];
        for (int i = 0; i < w.length; i++) out[i] = Double.parseDouble(w[i]);
        return out;
    }

    /** SVG path data, absolute M L Q C Z only (a command's letter can repeat its numbers, like SVG). */
    private static Shape path(String d) {
        Path2D.Double p = new Path2D.Double();
        String[] w = d.trim().replace(",", " ").split("\\s+");
        char cmd = 0;
        int i = 0;
        while (i < w.length) {
            String t = w[i];
            if (t.length() == 1 && Character.isLetter(t.charAt(0))) {
                cmd = t.charAt(0);
                i++;
                if (cmd == 'Z') {
                    p.closePath();
                    continue;
                }
            }
            switch (cmd) {
                case 'M': p.moveTo(num(w, i), num(w, i + 1)); i += 2; cmd = 'L'; break;
                case 'L': p.lineTo(num(w, i), num(w, i + 1)); i += 2; break;
                case 'Q': p.quadTo(num(w, i), num(w, i + 1), num(w, i + 2), num(w, i + 3)); i += 4; break;
                case 'C': p.curveTo(num(w, i), num(w, i + 1), num(w, i + 2), num(w, i + 3), num(w, i + 4), num(w, i + 5)); i += 6; break;
                default: throw new IllegalArgumentException("path: '" + t + "' (use M L Q C Z)");
            }
        }
        return p;
    }

    private static double num(String[] w, int i) {
        if (i >= w.length) throw new IllegalArgumentException("path: a number is missing at the end");
        return Double.parseDouble(w[i]);
    }

    /** Draws one icon in GUI units around (0, 0); an unknown name draws the default. */
    static void shape(String kind, Graphics2D g) {
        List<Part> parts = SET.get(kind);
        if (parts == null) parts = SET.get("block");
        for (Part p : parts) {
            if (p.fill) g.fill(p.shape);
            else g.draw(p.shape);
        }
    }

    private static Shape circle(double cx, double cy, double r) {
        return new Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2);
    }

}
