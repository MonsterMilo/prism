package prism.core.game;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import prism.api.Logger;

/**
 * Plugins' lines above players' name tags, drawn the way the game draws a name label
 * ({@code Render.renderLivingLabel}) so they look like the name and keep its distance and walls.
 * It's done here rather than by calling that method, since clients add their own bits to it
 * (Badlion puts its badge on every label, where the name's would go).
 *
 * <p>Two ways in: right after the game drew a player's name label (vanilla, Forge), each line goes one
 * row higher. Clients that draw names their own way (Lunar) never get there, so after the world is drawn
 * every player whose lines weren't drawn that frame gets them at the spot the game puts the name
 * (as the Prism mod did). Once the game's own labels have carried lines, that second way is off: a
 * player the game then draws no name for has it hidden (Hypixel hides everyone's in a game).
 */
public final class NametagRenderer {
    /** Lines for a player, bottom first; and whether any player has one. */
    public interface Model {
        List<String> above(UUID player);

        boolean any();
    }

    /** One label row in the world: the font's height times 1.15, at the game's label scale (as RenderPlayer steps over the score). */
    private static final double ROW = 9 * 1.15 * 0.02666667;
    /** The game only draws the score under a name this close (squared blocks), and labels this far. */
    private static final double SCORE_DIST_SQ = 100, MAX_DIST = 64;
    private final Mapped m;
    private final Supplier<Object> minecraft;
    private final Logger log;
    private boolean failed, drawing;
    /** Each way of drawing is logged the first time it's used. */
    private boolean saidLabel, saidWorld;
    private Class<?> player;
    private java.lang.reflect.Method getName;
    /** Label widths by text (the same lines come every frame), for the font they were measured with. */
    private final java.util.Map<String, Integer> widths = new java.util.HashMap<>();
    private Object widthFont;
    /** Players whose lines went up with their name label since the last world pass. */
    private final Set<Object> labelled = Collections.newSetFromMap(new IdentityHashMap<>());

    public NametagRenderer(String mappings, ClassLoader loader, Supplier<Object> minecraft, Logger log) {
        this.m = new Mapped(mappings, loader);
        this.minecraft = minecraft;
        this.log = log;
    }

    /** After the game drew a label: when it was a player's name, their lines go above it. */
    public void label(Object render, Object entity, String text, double x, double y, double z, int max, Model model) {
        if (failed || drawing || text == null || !model.any()) return;
        try {
            if (player == null) player = m.cls("EntityPlayer");
            if (!player.isInstance(entity)) return;
            List<String> lines = model.above((UUID) m.call("Entity#getUniqueID", entity));
            if (lines.isEmpty()) return;
            // only above the name itself, not the score under it or another label
            if (!text.equals(m.call("IChatComponent#getFormattedText", m.call("Entity#getDisplayName", entity)))) return;
            draw(entity, lines, x, y, z);
            labelled.add(entity);
            said("label");
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** After the world (and its labels) is drawn: lines for players the game didn't draw a name label for. */
    public void world(float partialTicks, Model model) {
        if (failed || drawing) return;
        try {
            // this client draws names with the game's labels: no name means the game hid it
            if (saidLabel || !model.any()) return;
            Object mc = minecraft.get();
            Object world = mc == null ? null : m.get("Minecraft#theWorld", mc);
            Object me = world == null ? null : m.get("Minecraft#thePlayer", mc);
            if (me == null || (Boolean) m.get("GameSettings#hideGUI", m.get("Minecraft#gameSettings", mc))) return;
            Object viewer = m.call("Minecraft#getRenderViewEntity", mc);
            Object rm = m.call("Minecraft#getRenderManager", mc);
            double vx = num(m.get("RenderManager#viewerPosX", rm)), vy = num(m.get("RenderManager#viewerPosY", rm)),
                    vz = num(m.get("RenderManager#viewerPosZ", rm));
            Object scoreboard = m.call("World#getScoreboard", world);
            boolean score = scoreboard != null && m.call("Scoreboard#getObjectiveInDisplaySlot", scoreboard, 2) != null;
            Object myTeam = teamOf(scoreboard, me);
            boolean drew = false;
            for (Object p : ((List<?>) m.get("World#playerEntities", world)).toArray()) {
                if (p == me || p == viewer || labelled.contains(p)) continue;
                // the game hides a sneaking player's name through walls and an invisible one's altogether
                if ((Boolean) m.call("Entity#isSneaking", p) || (Boolean) m.call("Entity#isInvisibleToPlayer", p, me)) continue;
                // nor a name the server hides (an enemy's, a whole team's): no line where there's no name
                if (!nameShown(teamOf(scoreboard, p), myTeam)) continue;
                List<String> lines = model.above((UUID) m.call("Entity#getUniqueID", p));
                if (lines.isEmpty()) continue;
                double x = lerp(p, "X", partialTicks) - vx, y = lerp(p, "Y", partialTicks) - vy, z = lerp(p, "Z", partialTicks) - vz;
                double d = x * x + y * y + z * z;
                if (d > MAX_DIST * MAX_DIST) continue;
                // where the name goes: one row up when the score under it shows
                draw(p, lines, x, y + (score && d < SCORE_DIST_SQ ? ROW : 0), z);
                drew = true;
                said("world");
            }
            if (drew) resync();
        } catch (Throwable t) {
            fail(t);
        } finally {
            labelled.clear();
        }
    }

    /**
     * The name label drawing was called outside the game's own entity pass, where a client's own
     * label code (Lunar's) can change the texture or colour behind the game's back. The game then
     * thinks its last texture is still bound and skips binding it again: the crosshair drew as a
     * white box. So it's made to set texture, texture switch and colour for real next time.
     */
    private void resync() {
        m.callStatic("GlStateManager#bindTexture", 0);
        m.callStatic("GlStateManager#disableTexture2D");
        m.callStatic("GlStateManager#enableTexture2D");
        m.callStatic("GlStateManager#color(FFFF)V", 0f, 0f, 0f, 0f);
        m.callStatic("GlStateManager#color(FFFF)V", 1f, 1f, 1f, 1f);
    }

    /** A player's scoreboard team, or null. */
    private Object teamOf(Object scoreboard, Object player) throws Exception {
        if (scoreboard == null) return null;
        Object profile = m.call("EntityPlayer#getGameProfile", player);
        if (profile == null) return null;
        if (getName == null || getName.getDeclaringClass() != profile.getClass()) getName = profile.getClass().getMethod("getName");
        Object name = getName.invoke(profile);
        return name == null ? null : m.call("Scoreboard#getPlayersTeam", scoreboard, name);
    }

    /** Whether the game shows a name on {@code team} to someone on {@code mine}, as it decides in 1.8.9. */
    private boolean nameShown(Object team, Object mine) {
        if (team == null) return true;
        Object rule = m.call("ScorePlayerTeam#getNameTagVisibility", team);
        // Team.EnumVisible, in order: ALWAYS, NEVER, HIDE_FOR_OTHER_TEAMS, HIDE_FOR_OWN_TEAM
        int r = rule instanceof Enum ? ((Enum<?>) rule).ordinal() : 0;
        if (r == 1) return false;
        if (r == 2) return mine == null || mine == team;
        if (r == 3) return mine == null || mine != team;
        return true;
    }

    /**
     * The lines, each as 1.8.9's renderLivingLabel draws one: faint through walls, bright where seen.
     * Set up once for all of a player's lines; each line one row higher in the world (worked out in
     * the label's own turned and scaled space).
     */
    private void draw(Object entity, List<String> lines, double x, double y, double z) throws Exception {
        drawing = true;
        try {
            Object mc = minecraft.get();
            Object font = m.get("Minecraft#fontRendererObj", mc);
            Object rm = m.call("Minecraft#getRenderManager", mc);
            float yaw = (float) num(m.get("RenderManager#playerViewY", rm)), pitch = (float) num(m.get("RenderManager#playerViewX", rm));
            double top = y + num(m.get("Entity#height", entity)) + 0.5;
            float s = 0.016666668f * 1.6f;
            double p = Math.toRadians(pitch);
            // one row up in the world, in the label's space: S^-1 Rx(-pitch) (0, ROW, 0)
            float stepY = (float) (-ROW * Math.cos(p) / s), stepZ = (float) (-ROW * Math.sin(p) / s);
            int n = lines.size();
            int[] w = new int[n];
            for (int i = 0; i < n; i++) w[i] = width(font, lines.get(i)) / 2;
            m.callStatic("GlStateManager#pushMatrix");
            try {
                m.callStatic("GlStateManager#translate(FFF)V", (float) x, (float) (top + ROW), (float) z);
                m.callStatic("GlStateManager#rotate(FFFF)V", -yaw, 0f, 1f, 0f);
                m.callStatic("GlStateManager#rotate(FFFF)V", pitch, 1f, 0f, 0f);
                m.callStatic("GlStateManager#scale(FFF)V", -s, -s, s);
                m.callStatic("GlStateManager#disableLighting");
                m.callStatic("GlStateManager#depthMask", false);
                m.callStatic("GlStateManager#disableDepth");
                // through walls: the backgrounds and faint text
                m.callStatic("GlStateManager#pushMatrix");
                for (int i = 0; i < n; i++) {
                    if (i > 0) m.callStatic("GlStateManager#translate(FFF)V", 0f, stepY, stepZ);
                    m.callStatic("Gui#drawRect", -w[i] - 1, -1, w[i] + 1, 8, 0x40000000);   // sets its own blend, and turns it off after
                    m.callStatic("GlStateManager#enableBlend");
                    m.callStatic("GlStateManager#tryBlendFuncSeparate", 770, 771, 1, 0);
                    m.callStatic("GlStateManager#enableTexture2D");
                    m.call("FontRenderer#drawString(Ljava/lang/String;III)I", font, lines.get(i), -w[i], 0, 553648127);
                }
                m.callStatic("GlStateManager#popMatrix");
                // where seen: bright
                m.callStatic("GlStateManager#enableDepth");
                m.callStatic("GlStateManager#depthMask", true);
                for (int i = 0; i < n; i++) {
                    if (i > 0) m.callStatic("GlStateManager#translate(FFF)V", 0f, stepY, stepZ);
                    m.call("FontRenderer#drawString(Ljava/lang/String;III)I", font, lines.get(i), -w[i], 0, -1);
                }
                m.callStatic("GlStateManager#enableLighting");
                m.callStatic("GlStateManager#disableBlend");
                m.callStatic("GlStateManager#color(FFFF)V", 1f, 1f, 1f, 1f);
            } finally {
                m.callStatic("GlStateManager#popMatrix");
            }
        } finally {
            drawing = false;
        }
    }

    private int width(Object font, String text) {
        if (font != widthFont || widths.size() > 512) {
            widths.clear();
            widthFont = font;
        }
        Integer w = widths.get(text);
        if (w == null) {
            w = (Integer) m.call("FontRenderer#getStringWidth", font, text);
            widths.put(text, w);
        }
        return w;
    }

    private double lerp(Object e, String axis, float pt) {
        double last = num(m.get("Entity#lastTickPos" + axis, e)), now = num(m.get("Entity#pos" + axis, e));
        return last + (now - last) * pt;
    }

    private static double num(Object o) { return ((Number) o).doubleValue(); }

    private void said(String how) {
        if (how.equals("label") ? saidLabel : saidWorld) return;
        if (how.equals("label")) saidLabel = true;
        else saidWorld = true;
        log.info(how.equals("label") ? "lines above names: drawn with the game's name labels"
                : "lines above names: drawn after the world for a player without a name label");
    }

    private void fail(Throwable t) {
        failed = true;
        drawing = false;
        log.error("can't draw lines above name tags on this client", t);
    }
}
