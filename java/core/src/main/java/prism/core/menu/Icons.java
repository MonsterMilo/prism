package prism.core.menu;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

import org.lwjgl.opengl.GL11;

/**
 * Small line icons for the menu's sidebar, about 10 GUI units across. Each is drawn smooth with Java2D
 * at the screen's real pixel size into a white texture (like {@link Text}'s glyphs), then tinted.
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

    /** The icon for a page, centred on (cx, cy). */
    static void draw(String page, float cx, float cy, int argb) {
        float sc = Paint.scale;
        String kind = kind(page);
        int size = Math.max(8, (int) Math.ceil(HALF * 2 * sc / 2) * 2);   // even, so the centre lands on a pixel edge
        String key = kind + "@" + size;
        Tex t = built.get(key);
        if (t == null) {
            t = build(kind, size, sc);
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

    private static String kind(String page) {
        switch (page) {
            case "prism": return "gear";
            case MenuModel.SOURCES: return "key";
            case MenuModel.CATALOG: return "plus";
            case "stats": return "bars";
            case "nicks": return "person";
            case "tags": return "tag";
            case "lobby": return "hourglass";
            case "anticheat": return "shield";
            case "helpers": return "clock";
            case "visuals": return "eye";
            case "snipers": return "crosshair";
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

    private static Tex build(String kind, int size, float sc) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.translate(size / 2.0, size / 2.0);
        g.scale(sc, sc);
        g.setColor(Color.WHITE);
        g.setStroke(LINE);
        shape(kind, g);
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

    /** Draws one icon in GUI units around (0, 0). */
    static void shape(String kind, Graphics2D g) {
        switch (kind) {
            case "gear": {
                Path2D p = new Path2D.Float();
                int teeth = 8;
                for (int i = 0; i < teeth; i++) {
                    double a = Math.PI * 2 * i / teeth, w = Math.PI / teeth;
                    point(p, i == 0, 3.3, a - w * 0.62);
                    point(p, false, 4.6, a - w * 0.34);
                    point(p, false, 4.6, a + w * 0.34);
                    point(p, false, 3.3, a + w * 0.62);
                }
                p.closePath();
                g.draw(p);
                g.draw(circle(0, 0, 1.4));
                break;
            }
            case "key":
                g.draw(circle(-2.5, 0, 2.1));
                g.draw(new Line2D.Float(-0.4f, 0, 4.6f, 0));
                g.draw(new Line2D.Float(3.5f, 0, 3.5f, 2.1f));
                g.draw(new Line2D.Float(1.9f, 0, 1.9f, 1.5f));
                break;
            case "plus":
                g.draw(new RoundRectangle2D.Float(-4.5f, -4.5f, 9, 9, 4.6f, 4.6f));
                g.draw(new Line2D.Float(-2.1f, 0, 2.1f, 0));
                g.draw(new Line2D.Float(0, -2.1f, 0, 2.1f));
                break;
            case "bars":
                g.fill(new RoundRectangle2D.Float(-4.4f, 0.4f, 2.3f, 4.2f, 1.2f, 1.2f));
                g.fill(new RoundRectangle2D.Float(-1.15f, -2.1f, 2.3f, 6.7f, 1.2f, 1.2f));
                g.fill(new RoundRectangle2D.Float(2.1f, -4.6f, 2.3f, 9.2f, 1.2f, 1.2f));
                break;
            case "person": {
                g.draw(circle(0, -2.5, 2));
                Path2D p = new Path2D.Float();
                p.moveTo(-3.9, 4.6);
                p.curveTo(-3.9, 1.8, -2.2, 0.9, 0, 0.9);
                p.curveTo(2.2, 0.9, 3.9, 1.8, 3.9, 4.6);
                g.draw(p);
                break;
            }
            case "tag": {
                g.draw(poly(-4.3, -4.3, 0.5, -4.3, 4.5, -0.3, -0.3, 4.5, -4.3, 0.5));
                g.fill(circle(-2, -2, 0.9));
                break;
            }
            case "hourglass":
                g.draw(new Line2D.Float(-3.4f, -4.5f, 3.4f, -4.5f));
                g.draw(new Line2D.Float(-3.4f, 4.5f, 3.4f, 4.5f));
                g.draw(poly(-2.6, -4.5, 2.6, -4.5, 0.5, 0, 2.6, 4.5, -2.6, 4.5, -0.5, 0));
                break;
            case "shield": {
                Path2D p = new Path2D.Float();
                p.moveTo(0, -4.8);
                p.lineTo(3.8, -3.4);
                p.lineTo(3.8, -0.4);
                p.quadTo(3.5, 3.2, 0, 4.8);
                p.quadTo(-3.5, 3.2, -3.8, -0.4);
                p.lineTo(-3.8, -3.4);
                p.closePath();
                g.draw(p);
                break;
            }
            case "clock": {
                g.draw(circle(0, 0, 4.3));
                Path2D p = new Path2D.Float();
                p.moveTo(0, -2.5);
                p.lineTo(0, 0);
                p.lineTo(1.9, 1.2);
                g.draw(p);
                break;
            }
            case "eye": {
                Path2D p = new Path2D.Float();
                p.moveTo(-4.8, 0);
                p.quadTo(0, -5.4, 4.8, 0);
                p.quadTo(0, 5.4, -4.8, 0);
                p.closePath();
                g.draw(p);
                g.fill(circle(0, 0, 1.5));
                break;
            }
            case "crosshair":
                g.draw(circle(0, 0, 3.6));
                g.draw(new Line2D.Float(0, -5, 0, -2));
                g.draw(new Line2D.Float(0, 2, 0, 5));
                g.draw(new Line2D.Float(-5, 0, -2, 0));
                g.draw(new Line2D.Float(2, 0, 5, 0));
                break;
            default:
                g.draw(new RoundRectangle2D.Float(-4, -4, 8, 8, 4, 4));
                g.fill(circle(0, 0, 1.2));
                break;
        }
    }

    private static void point(Path2D p, boolean first, double r, double a) {
        double x = Math.cos(a) * r, y = Math.sin(a) * r;
        if (first) p.moveTo(x, y);
        else p.lineTo(x, y);
    }

    private static Shape circle(double cx, double cy, double r) {
        return new Ellipse2D.Double(cx - r, cy - r, r * 2, r * 2);
    }

    /** A closed polygon from x0, y0, x1, y1, ... */
    private static Shape poly(double... xy) {
        Path2D p = new Path2D.Double();
        p.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) p.lineTo(xy[i], xy[i + 1]);
        p.closePath();
        return p;
    }
}
