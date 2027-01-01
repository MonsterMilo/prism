package prism.core.menu;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.opengl.GL11;

import prism.api.tab.TabIcon;

/**
 * The tab list's icons ({@link TabIcon}), from prism/tab-icons.txt: each drawn with Java2D at the screen's
 * real pixel size into a white texture, then tinted, with a small shadow like the game's text. Render thread,
 * except {@link #has}.
 */
public final class TabIcons {
    private TabIcons() {}

    /** An icon's size in GUI units (a tab row is 8 high), and how far apart two start. */
    public static final int SIZE = 8, STEP = 9;
    private static final float CANVAS = 24f;
    private static final IntBuffer VIEWPORT = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asIntBuffer();

    /** One icon to draw, with its top left corner in GUI units and its opacity (0 to 1). */
    public static final class Spot {
        final TabIcon icon;
        final int x, y;
        final float alpha;

        public Spot(TabIcon icon, int x, int y, float alpha) {
            this.icon = icon;
            this.x = x;
            this.y = y;
            this.alpha = alpha;
        }
    }

    private static final class Shapes {
        /** Each icon's shape by name; an unreadable file means no icons, never a broken tab list. */
        static final Map<String, String> ALL = load();

        private static Map<String, String> load() {
            Map<String, String> out = new HashMap<>();
            try (InputStream in = TabIcons.class.getResourceAsStream("/prism/tab-icons.txt")) {
                if (in == null) return out;
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String line; (line = r.readLine()) != null; ) {
                    int sp = line.indexOf(' ');
                    if (sp > 0 && line.charAt(0) != '#') out.put(line.substring(0, sp), line.substring(sp + 1));
                }
            } catch (IOException e) {
                out.clear();
            }
            return out;
        }
    }

    /** Textures by icon and pixel size, least recently used first. */
    private static final Map<String, Integer> built = new LinkedHashMap<String, Integer>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            if (size() <= 64) return false;
            GL11.glDeleteTextures(eldest.getValue());
            return true;
        }
    };

    /** Whether there's an icon with this name (without {@code mdi-}). Any thread. */
    public static boolean has(String name) { return Shapes.ALL.containsKey(name); }

    /** Draws icons on a screen {@code guiWidth} GUI units wide, leaving the game's GL state as it was. */
    public static void draw(List<Spot> spots, int guiWidth) {
        if (spots.isEmpty()) return;
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        int vw = VIEWPORT.get(2);
        float scale = guiWidth > 0 && vw > 0 ? (float) vw / guiWidth : 2f;
        int px = Math.max(SIZE, Math.round(SIZE * scale));
        float shadow = Math.max(1, Math.round(scale / 2)) / scale;   // half a GUI unit: a whole one blurs something this small
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT | GL11.GL_TEXTURE_BIT);
        try {
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            for (Spot s : spots) {
                String key = s.icon.name() + "@" + px;
                Integer tex = built.get(key);
                if (tex == null) {
                    String shape = Shapes.ALL.get(s.icon.name());
                    if (shape == null) continue;
                    tex = upload(raster(shape, px));
                    built.put(key, tex);
                }
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                int rgb = s.icon.rgb();
                quad(s.x + shadow, s.y + shadow, (rgb >> 2) & 0x3F3F3F, s.alpha);   // the game's text shadow: a quarter of the colour
                quad(s.x, s.y, rgb, s.alpha);
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    private static void quad(float x, float y, int rgb, float alpha) {
        GL11.glColor4f(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, alpha);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0);
        GL11.glVertex2f(x, y);
        GL11.glTexCoord2f(0, 1);
        GL11.glVertex2f(x, y + SIZE);
        GL11.glTexCoord2f(1, 1);
        GL11.glVertex2f(x + SIZE, y + SIZE);
        GL11.glTexCoord2f(1, 0);
        GL11.glVertex2f(x + SIZE, y);
        GL11.glEnd();
    }

    /** A shape (absolute M, L, C and Z on a 24x24 canvas) in white, {@code px} pixels across. */
    static BufferedImage raster(String shape, int px) {
        Path2D p = new Path2D.Float(Path2D.WIND_NON_ZERO);
        String[] t = shape.split(" ");
        for (int i = 0; i < t.length; ) {
            switch (t[i].charAt(0)) {
                case 'M': p.moveTo(num(t, i + 1), num(t, i + 2)); i += 3; break;
                case 'L': p.lineTo(num(t, i + 1), num(t, i + 2)); i += 3; break;
                case 'C': p.curveTo(num(t, i + 1), num(t, i + 2), num(t, i + 3), num(t, i + 4), num(t, i + 5), num(t, i + 6)); i += 7; break;
                default: p.closePath(); i++;
            }
        }
        BufferedImage img = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        if (px == 16) g.translate(-0.5, 0);   // GUI scale 2: a "!" in the middle lands on one pixel instead of blurring over two
        g.scale(px / CANVAS, px / CANVAS);
        g.setColor(Color.WHITE);
        g.fill(p);
        g.dispose();
        return img;
    }

    private static float num(String[] t, int i) { return Float.parseFloat(t[i]); }

    private static int upload(BufferedImage img) {
        int size = img.getWidth();
        ByteBuffer buf = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.nativeOrder());
        for (int p : img.getRGB(0, 0, size, size, null, 0, size)) buf.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) (p >>> 24));
        buf.flip();
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);   // the game relies on its own alignment
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, size, size, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glPopClientAttrib();
        return id;
    }

    /** Frees the textures (client thread, when Prism unloads). */
    static void dispose() {
        for (int id : built.values()) GL11.glDeleteTextures(id);
        built.clear();
    }
}
