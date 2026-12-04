package prism.core.game;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.Subscription;
import prism.api.Visuals;
import prism.api.chat.ChatBox;

/**
 * The chat box and the small drawing changes behind {@link ChatBox} and {@link Visuals}, run from the
 * hooks on the client thread:
 * <ul>
 * <li>filters: after GuiNewChat.setChatLine adds a message's wrapped lines to the lines it draws,
 * a hidden message's lines are taken out again (the message stays in the history, so refreshChat
 * brings it back);</li>
 * <li>faces: drawChat's loop is followed line by line; a line from a player has its text moved
 * right and the face drawn in front, and hovering is moved the same way;</li>
 * <li>hotbar: the selection box (the second texture drawn by renderTooltip) is moved by how far
 * the slide still has to go;</li>
 * <li>hitboxes: the white outline of a player's hitbox is given their colour;</li>
 * <li>tag: "Prism" in the [Prism] tag that starts Prism's lines is drawn again over the game's
 * two-colour letters, blended smoothly from aqua through blue to pink.</li>
 * </ul>
 */
public final class ChatBoxImpl implements ChatBox, Visuals {
    /** Room for a face before a line: 8 pixels and a gap. */
    static final int FACE = 9;
    private static final float SLIDE_PER_MS = 0.018f;
    private static final String PLAYER_INFO = "NetHandlerPlayClient#getPlayerInfo(Ljava/lang/String;)Lnet/minecraft/client/network/NetworkPlayerInfo;";

    private final Mapped m;
    private final ClassLoader loader;
    private final Supplier<Object> minecraft;
    private final Consumer<Runnable> onClient;
    private final Logger log;
    private final List<Predicate<String>> filters = new CopyOnWriteArrayList<>();
    private final List<Function<String, String>> senders = new CopyOnWriteArrayList<>();
    private final List<Object> slides = new CopyOnWriteArrayList<>();
    private final List<Function<UUID, Integer>> hitboxes = new CopyOnWriteArrayList<>();
    private final List<java.util.function.Supplier<String>> bars = new CopyOnWriteArrayList<>();
    private boolean linesBroken, facesBroken, hotbarBroken, boxesBroken, tagsBroken;

    /**
     * The newest few drawn lines before setChatLine added a message's (null when not watching). Only
     * the front: copying every drawn line per message made redrawing a long chat (Lunar keeps
     * thousands of lines) take seconds. A few, not one, because setChatLine first deletes older lines
     * with the same id, which may be the newest.
     */
    private Set<Object> before;
    private static final int HEADS = 32;
    /** The first drawn line of a message from a player, and who. */
    private final Map<Object, String> faces = new WeakHashMap<>();

    public ChatBoxImpl(String mappings, ClassLoader loader, Supplier<Object> minecraft, Consumer<Runnable> onClient, Logger log) {
        this.m = new Mapped(mappings, loader);
        this.loader = loader;
        this.minecraft = minecraft;
        this.onClient = onClient;
        this.log = log;
    }

    // ------------------------------------------------------------------ API

    @Override
    public Subscription filter(Predicate<String> visible) {
        if (visible == null) throw new IllegalArgumentException("visible");
        filters.add(visible);
        return () -> {
            if (filters.remove(visible)) refresh();
        };
    }

    @Override
    public void refresh() {
        onClient.accept(() -> {
            Object chat = chat();
            if (chat == null || linesBroken) return;
            try {
                rebuild(chat);
            } catch (RuntimeException e) {
                linesBroken = true;
                log.error("refreshing the chat failed", e);
            }
        });
    }

    /**
     * Draws the chat's lines again from its history, like vanilla's refreshChat, so every filter is
     * asked again. Done here rather than through refreshChat, which a client may change (on Lunar,
     * lines a filter had hidden didn't come back, so the chat tabs couldn't go back to All). With no
     * history to draw from, refreshChat is used after all.
     */
    private boolean noResetScroll;

    private void rebuild(Object chat) {
        List<?> history = (List<?>) m.get("GuiNewChat#chatLines", chat);
        @SuppressWarnings("unchecked")
        List<Object> drawn = (List<Object>) m.get("GuiNewChat#drawnChatLines", chat);
        if (history == null || drawn == null || history.isEmpty()) {
            m.call("GuiNewChat#refreshChat", chat);
            return;
        }
        long t0 = System.nanoTime();
        Object[] all = history.toArray();   // setChatLine may touch the history list
        // newest first: the lines the filters show, up to REBUILD_MAX (a client can keep thousands)
        List<Object> lines = new ArrayList<>();
        for (int i = 0; i < all.length && lines.size() < REBUILD_MAX; i++) {
            if (shown(textOf(m.call("ChatLine#getChatComponent", all[i])))) lines.add(all[i]);
        }
        drawn.clear();
        if (!noResetScroll) {
            try {
                m.call("GuiNewChat#resetScroll", chat);
            } catch (IllegalStateException e) {   // only the scroll position: the lines matter more
                noResetScroll = true;
                log.warn("the chat's scroll can't be reset: " + e.getMessage());
            }
        }
        for (int i = lines.size() - 1; i >= 0; i--) {
            Object line = lines.get(i);
            m.call("GuiNewChat#setChatLine", chat, m.call("ChatLine#getChatComponent", line),
                    m.call("ChatLine#getChatLineID", line), m.call("ChatLine#getUpdatedCounter", line), true);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (ms >= 50) log.info("chat redrawn in " + ms + " ms (" + lines.size() + " of " + all.length + " lines)");
    }

    /** The most messages a redraw puts back (the newest; vanilla shows 100 lines). */
    private static final int REBUILD_MAX = 300;

    private boolean shown(String text) {
        for (Predicate<String> f : filters) if (!visible(f, text)) return false;
        return true;
    }

    @Override
    public Subscription heads(Function<String, String> sender) {
        if (sender == null) throw new IllegalArgumentException("sender");
        senders.add(sender);
        return () -> {
            if (senders.remove(sender)) refresh();
        };
    }

    private volatile boolean facesPossible = true;

    /** Whether the hooks that move lines for faces were placed. */
    public void facesAvailable(boolean yes) { facesPossible = yes; }

    @Override
    public boolean headsAvailable() { return facesPossible; }

    @Override
    public boolean open() {
        Object mc = minecraft.get();
        Object screen = mc == null ? null : m.get("Minecraft#currentScreen", mc);
        return screen != null && m.cls("GuiChat").isInstance(screen);
    }

    @Override
    public String input() {
        Object mc = minecraft.get();
        Object screen = mc == null ? null : m.get("Minecraft#currentScreen", mc);
        if (screen == null || !m.cls("GuiChat").isInstance(screen)) return null;
        return (String) m.call("GuiTextField#getText", m.get("GuiChat#inputField", screen));
    }

    @Override
    public float lineHeight() {
        Object chat = chat();
        return chat == null ? 9 : 9 * (Float) m.call("GuiNewChat#getChatScale", chat);
    }

    @Override
    public Subscription hotbarSlide() {
        Object token = new Object();
        slides.add(token);
        return () -> slides.remove(token);
    }

    @Override
    public Subscription hitboxColors(Function<UUID, Integer> color) {
        if (color == null) throw new IllegalArgumentException("color");
        hitboxes.add(color);
        return () -> hitboxes.remove(color);
    }

    @Override
    public Subscription actionBar(java.util.function.Supplier<String> text) {
        if (text == null) throw new IllegalArgumentException("text");
        bars.add(text);
        return () -> bars.remove(text);
    }

    // ------------------------------------------------------------------ the action bar (GuiIngame.setRecordPlaying)

    /** Shown again every 10 ticks: the game shows a line for 60 ticks and fades it over the last 20. */
    private static final int BAR_EVERY = 10;
    private String barShown;
    private int barTicks;
    private boolean barBroken;

    /** The server sent action bar text: plugins' line goes back over it on the next tick (theirs is shown only while ours is empty). */
    public void serverActionBar() {
        barShown = null;
        barTicks = BAR_EVERY;
    }

    /** Each tick on the client thread: plugins' action bar line. */
    public void tick() {
        if (barBroken || (bars.isEmpty() && barShown == null) || ++barTicks < BAR_EVERY) return;
        barTicks = 0;
        String text = null;
        for (java.util.function.Supplier<String> b : bars) {
            try {
                text = b.get();
            } catch (RuntimeException e) {   // plugins' own are guarded with their name; this is a last stop
                log.error("an action bar line failed", e);
            }
            if (text != null && !text.isEmpty()) break;
            text = null;
        }
        Object mc = minecraft.get();
        Object gui = mc == null ? null : m.get("Minecraft#ingameGUI", mc);
        if (gui == null) return;
        try {
            if (text != null) {
                m.call("GuiIngame#setRecordPlaying(Ljava/lang/String;Z)V", gui, text, false);
                barShown = text;
            } else if (barShown != null) {   // ours goes away now, unless the server's replaced it
                if (barShown.equals(m.get("GuiIngame#recordPlaying", gui))) m.set("GuiIngame#recordPlayingUpFor", gui, 0);
                barShown = null;
            }
        } catch (RuntimeException e) {
            barBroken = true;
            log.error("the action bar isn't available", e);
        }
    }

    private Object chat() {
        Object mc = minecraft.get();
        Object gui = mc == null ? null : m.get("Minecraft#ingameGUI", mc);
        return gui == null ? null : m.call("GuiIngame#getChatGUI", gui);
    }

    // ------------------------------------------------------------------ lines (GuiNewChat.setChatLine)

    /** setChatLine is starting. */
    public void lineStart(Object chat) {
        before = null;
        if (linesBroken || (filters.isEmpty() && senders.isEmpty())) return;
        try {
            List<?> drawn = (List<?>) m.get("GuiNewChat#drawnChatLines", chat);
            Set<Object> was = Collections.newSetFromMap(new IdentityHashMap<>());
            for (int i = 0; i < drawn.size() && i < HEADS; i++) was.add(drawn.get(i));
            before = was;
        } catch (RuntimeException e) {
            linesBroken = true;
            log.error("chat lines not available", e);
        }
    }

    /** setChatLine added {@code component}'s lines (in front of the others). */
    public void lineEnd(Object chat, Object component) {
        Set<Object> was = before;
        before = null;
        if (was == null) return;
        try {
            @SuppressWarnings("unchecked")
            List<Object> drawn = (List<Object>) m.get("GuiNewChat#drawnChatLines", chat);
            // the new lines are in front of the old ones (all of them if those were trimmed off the end)
            int added = 0;
            while (added < drawn.size() && !was.contains(drawn.get(added))) added++;
            if (added == 0) return;
            String text = textOf(component);
            for (Predicate<String> f : filters) {
                if (!visible(f, text)) {
                    for (int i = 0; i < added; i++) drawn.remove(0);
                    return;
                }
            }
            String who = sender(text);
            if (who != null) faces.put(drawn.get(added - 1), who);
        } catch (RuntimeException e) {
            linesBroken = true;
            log.error("chat lines not available", e);
        }
    }

    private String textOf(Object component) {
        Object s = m.call("IChatComponent#getUnformattedText", component);
        return s == null ? "" : s.toString().replaceAll("\u00a7.", "");
    }

    private String sender(String text) {
        for (Function<String, String> f : senders) {
            String who;
            try {
                who = f.apply(text);
            } catch (RuntimeException e) {   // plugins' own are guarded with their name; this is a last stop
                log.error("chat faces failed", e);
                continue;
            }
            if (who != null && !who.isEmpty()) return who;
        }
        return null;
    }

    private boolean visible(Predicate<String> f, String text) {
        try {
            return f.test(text);
        } catch (RuntimeException e) {
            log.error("a chat filter failed", e);
            return true;
        }
    }

    // ------------------------------------------------------------------ faces (GuiNewChat.drawChat)

    private static final class Drawn {
        final Object line;
        final int row, alpha;
        final String who;
        final boolean tag;

        Drawn(Object line, int row, int alpha, String who, boolean tag) {
            this.line = line;
            this.row = row;
            this.alpha = alpha;
            this.who = who;
            this.tag = tag;
        }
    }

    /** The lines drawChat is drawing this frame, in its order. */
    private final List<Drawn> drawing = new ArrayList<>();
    private int next;
    private boolean moved, textSeen;

    /** drawChat is starting: works out which lines it draws, like its own loop. */
    public void drawStart(Object chat, int updateCounter) {
        drawing.clear();
        next = 0;
        moved = false;
        textSeen = false;
        tagNext = null;
        boolean withFaces = !facesBroken && !senders.isEmpty() && !faces.isEmpty();
        if (!withFaces && tagsBroken) return;
        try {
            Object mc = minecraft.get();
            List<?> drawn = (List<?>) m.get("GuiNewChat#drawnChatLines", chat);
            int lines = (Integer) m.call("GuiNewChat#getLineCount", chat);
            int scroll = (Integer) m.get("GuiNewChat#scrollPos", chat);
            boolean open = (Boolean) m.call("GuiNewChat#getChatOpen", chat);
            try {
                chatWidth = (int) Math.ceil((Integer) m.call("GuiNewChat#getChatWidth", chat) / (Float) m.call("GuiNewChat#getChatScale", chat));
            } catch (RuntimeException e) {
                chatWidth = 0;   // no wider backgrounds, the rest still works
            }
            float opacity = (Float) m.get("GameSettings#chatOpacity", m.get("Minecraft#gameSettings", mc)) * 0.9f + 0.1f;
            Object net = m.call("Minecraft#getNetHandler", mc);
            for (int i = 0; i + scroll < drawn.size() && i < lines; i++) {
                Object line = drawn.get(i + scroll);
                if (line == null) continue;
                int age = updateCounter - (Integer) m.call("ChatLine#getUpdatedCounter", line);
                if (age >= 200 && !open) continue;
                double d = 1.0 - age / 200.0;
                d = Math.max(0, Math.min(1, d * 10));
                int alpha = (int) ((open ? 255 : 255 * d * d) * opacity);
                if (alpha <= 3) continue;
                String who = withFaces ? faces.get(line) : null;
                if (who != null && net != null && m.call(PLAYER_INFO, net, who) == null) who = null;   // no skin: no room
                boolean tag = !tagsBroken && tagged(line);
                drawing.add(new Drawn(line, i, alpha, who, tag));
            }
        } catch (RuntimeException e) {
            facesBroken = true;
            tagsBroken = true;
            drawing.clear();
            log.error("chat faces not available", e);
        }
    }

    /** The chat's width inside drawChat (its own units), for the wider backgrounds; 0 = unknown. */
    private int chatWidth;

    /** drawChat is about to draw a line's background (or its scroll bar). */
    public void beforeRect() {
        drawTag();
        unmove();
        // a line with a face is moved right by it: its background reaches that much further, so the
        // end of a long first line stays on the dark box
        if (next >= drawing.size() || chatWidth <= 0) return;
        Drawn d = drawing.get(next);
        if (d.who == null) return;
        try {
            int y = -d.row * 9;
            m.callStatic("Gui#drawRect", chatWidth + 4, y - 9, chatWidth + 4 + FACE, y, (d.alpha / 2) << 24);
        } catch (RuntimeException e) {
            chatWidth = 0;
            log.error("chat face background failed", e);
        }
    }

    /** drawChat is about to draw the next line's text. */
    public void beforeText() {
        drawTag();
        unmove();
        textSeen = true;
        if (next >= drawing.size()) return;
        Drawn d = drawing.get(next++);
        if (d.tag) tagNext = d;   // drawn over the game's text, once it's there
        if (d.who == null) return;
        try {
            m.callStatic("GlStateManager#pushMatrix");
            moved = true;   // popped by unmove() even if the translate fails
            m.callStatic("GlStateManager#translate(FFF)V", (float) FACE, 0f, 0f);
        } catch (RuntimeException e) {
            facesBroken = true;
            log.error("chat faces failed", e);
        }
    }

    private void unmove() {
        if (!moved) return;
        moved = false;
        m.callStatic("GlStateManager#popMatrix");
    }

    /** drawChat is done: the faces go in front of the moved lines. */
    public void drawEnd(Object chat) {
        unmove();
        if (tagNext != null) {   // the top line had the tag: drawChat already dropped its position, so set it again
            try {
                m.callStatic("GlStateManager#pushMatrix");
                try {
                    float scale = (Float) m.call("GuiNewChat#getChatScale", chat);
                    m.callStatic("GlStateManager#translate(FFF)V", 2f, 20f, 0f);
                    m.callStatic("GlStateManager#scale(FFF)V", scale, scale, 1f);
                    if (tagNext.who != null) m.callStatic("GlStateManager#translate(FFF)V", (float) FACE, 0f, 0f);
                    drawTag();
                } finally {
                    m.callStatic("GlStateManager#popMatrix");
                }
            } catch (RuntimeException e) {
                tagsBroken = true;
                log.error("chat tag gradient not available", e);
            }
        }
        if (drawing.isEmpty() || !textSeen) return;   // the text wasn't moved (another client's chat): no faces
        try {
            Object mc = minecraft.get();
            Object net = m.call("Minecraft#getNetHandler", mc);
            if (net == null) return;
            float scale = (Float) m.call("GuiNewChat#getChatScale", chat);
            Object textures = m.call("Minecraft#getTextureManager", mc);
            m.callStatic("GlStateManager#pushMatrix");
            try {   // popped even when a face fails, so the rest of the screen isn't moved
                m.callStatic("GlStateManager#translate(FFF)V", 2f, 20f, 0f);
                m.callStatic("GlStateManager#scale(FFF)V", scale, scale, 1f);
                m.callStatic("GlStateManager#enableBlend");
                for (Drawn d : drawing) {
                    if (d.who == null) continue;
                    Object info = m.call(PLAYER_INFO, net, d.who);
                    if (info == null) continue;
                    m.call("TextureManager#bindTexture", textures, m.call("NetworkPlayerInfo#getLocationSkin", info));
                    m.callStatic("GlStateManager#color(FFFF)V", 1f, 1f, 1f, d.alpha / 255f);
                    int y = -d.row * 9 - 8;
                    m.callStatic("Gui#drawScaledCustomSizeModalRect", 0, y, 8f, 8f, 8, 8, 8, 8, 64f, 64f);
                    m.callStatic("Gui#drawScaledCustomSizeModalRect", 0, y, 40f, 8f, 8, 8, 8, 8, 64f, 64f);
                }
            } finally {
                m.callStatic("GlStateManager#color(FFFF)V", 1f, 1f, 1f, 1f);
                m.callStatic("GlStateManager#popMatrix");
            }
        } catch (RuntimeException e) {
            facesBroken = true;
            log.error("chat faces failed", e);
        } finally {
            drawing.clear();
        }
    }

    /**
     * GuiNewChat.getChatComponent(mouseX, mouseY) is starting: args are {chat, mouseX, mouseY} in screen
     * pixels; over a line with a face, mouseX moves left by the face so the right word is found.
     */
    public void hovering(Object[] args) {
        if (facesBroken || senders.isEmpty() || faces.isEmpty()) return;
        try {
            Object chat = args[0];
            if (!(Boolean) m.call("GuiNewChat#getChatOpen", chat)) return;
            Object mc = minecraft.get();
            Object res = m.construct("ScaledResolution", new Class<?>[] {m.cls("Minecraft")}, mc);
            int factor = (Integer) m.call("ScaledResolution#getScaleFactor", res);
            float scale = (Float) m.call("GuiNewChat#getChatScale", chat);
            int y = (int) Math.floor(((Integer) args[2] / factor - 27) / scale);
            if (y < 0) return;
            List<?> drawn = (List<?>) m.get("GuiNewChat#drawnChatLines", chat);
            int row = y / 9 + (Integer) m.get("GuiNewChat#scrollPos", chat);
            if (row < 0 || row >= drawn.size() || faces.get(drawn.get(row)) == null) return;
            args[1] = (Integer) args[1] - Math.round(FACE * scale * factor);
        } catch (RuntimeException e) {
            facesBroken = true;
            log.error("chat faces failed", e);
        }
    }

    // ------------------------------------------------------------------ the [Prism] tag's gradient

    /** How Prism's lines start (prism.api.chat.Style.TAG): the game draws "Prism" in aqua and pink. */
    private static final String TAG_START = "\u00a78[", TAG_WORD = "Prism",
            TAG_CODES = TAG_START + "\u00a7bPri\u00a7dsm\u00a78]";
    /** Aqua, blue, pink. */
    private static final int[] STOPS = {0x55FFFF, 0x5577FF, 0xFF55FF};
    private static final int GL_QUADS = 7;
    /** Whether a drawn line starts with the tag (lines are kept until the chat drops them). */
    private final Map<Object, Boolean> tagged = new WeakHashMap<>();
    /** The line whose text the game is drawing now, when it has the tag. */
    private Drawn tagNext;
    private java.lang.invoke.MethodHandle glBegin, glEnd, glColor, glTex, glVertex;

    private boolean tagged(Object line) {
        Boolean t = tagged.get(line);
        if (t == null) {
            Object text = m.call("IChatComponent#getFormattedText", m.call("ChatLine#getChatComponent", line));
            String s = text == null ? "" : text.toString();
            while (s.startsWith("\u00a7r")) s = s.substring(2);
            t = s.startsWith(TAG_CODES);
            tagged.put(line, t);
        }
        return t;
    }

    /**
     * Draws "Prism" over the game's letters, glyph by glyph from the font texture, with each glyph's
     * corners coloured along the gradient so it blends across the word (and inside each letter).
     * Runs while the line's own position is still in effect, right after the game drew it.
     */
    private void drawTag() {
        Drawn d = tagNext;
        tagNext = null;
        if (d == null || tagsBroken) return;
        try {
            Object fr = m.get("Minecraft#fontRendererObj", minecraft.get());
            if ((Boolean) m.call("FontRenderer#getUnicodeFlag", fr)) return;   // other glyphs: the codes stay
            if (glBegin == null) gl();
            float x0 = (Integer) m.call("FontRenderer#getStringWidth", fr, TAG_START);
            float width = (Integer) m.call("FontRenderer#getStringWidth", fr, TAG_WORD);
            float y = -d.row * 9 - 8;
            float a = d.alpha / 255f;
            Object textures = m.call("Minecraft#getTextureManager", minecraft.get());
            m.call("TextureManager#bindTexture", textures, m.get("FontRenderer#locationFontTexture", fr));
            m.callStatic("GlStateManager#enableTexture2D");
            m.callStatic("GlStateManager#enableBlend");
            for (int pass = 0; pass < 2; pass++) {   // the shadow (a quarter as bright, 1 down and right), then the letters
                float off = pass == 0 ? 1 : 0, dim = pass == 0 ? 0.25f : 1f;
                glBegin.invoke(GL_QUADS);
                float x = x0;
                for (int i = 0; i < TAG_WORD.length(); i++) {
                    char c = TAG_WORD.charAt(i);
                    int w = (Integer) m.call("FontRenderer#getCharWidth", fr, c);
                    float f = w - 1.01f;   // the glyph's drawn width, like FontRenderer.renderDefaultChar
                    float u = (c % 16) * 8 / 128f, v = (c / 16) * 8 / 128f, du = f / 128f, dv = 7.99f / 128f;
                    float l = x + off, r = x + f + off, top = y + off, bottom = y + 7.99f + off;
                    vertex(color((x - x0) / width), dim, a, u, v, l, top);
                    vertex(color((x - x0) / width), dim, a, u, v + dv, l, bottom);
                    vertex(color((x + f - x0) / width), dim, a, u + du, v + dv, r, bottom);
                    vertex(color((x + f - x0) / width), dim, a, u + du, v, r, top);
                    x += w;
                }
                glEnd.invoke();
            }
        } catch (Throwable t) {
            tagsBroken = true;
            log.error("chat tag gradient not available", t);
        } finally {
            try {   // the game keeps its last colour: make it set the next one for real
                m.callStatic("GlStateManager#color(FFFF)V", 0f, 0f, 0f, 0f);
                m.callStatic("GlStateManager#color(FFFF)V", 1f, 1f, 1f, 1f);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void vertex(int rgb, float dim, float a, float u, float v, float x, float y) throws Throwable {
        glColor.invoke((rgb >> 16 & 255) / 255f * dim, (rgb >> 8 & 255) / 255f * dim, (rgb & 255) / 255f * dim, a);
        glTex.invoke(u, v);
        glVertex.invoke(x, y, 0f);
    }

    /** The gradient's colour at {@code t} (0 to 1 across the word). */
    static int color(float t) {
        t = Math.max(0, Math.min(1, t)) * (STOPS.length - 1);
        int k = Math.min((int) t, STOPS.length - 2);
        float f = t - k;
        int a = STOPS[k], b = STOPS[k + 1], out = 0;
        for (int sh = 16; sh >= 0; sh -= 8) out |= Math.round((a >> sh & 255) * (1 - f) + (b >> sh & 255) * f) << sh;
        return out;
    }

    private void gl() throws ReflectiveOperationException {
        Class<?> gl = Class.forName("org.lwjgl.opengl.GL11", false, loader);
        java.lang.invoke.MethodHandles.Lookup l = java.lang.invoke.MethodHandles.publicLookup();
        java.lang.invoke.MethodType f2 = java.lang.invoke.MethodType.methodType(void.class, float.class, float.class);
        glBegin = l.findStatic(gl, "glBegin", java.lang.invoke.MethodType.methodType(void.class, int.class));
        glEnd = l.findStatic(gl, "glEnd", java.lang.invoke.MethodType.methodType(void.class));
        glColor = l.findStatic(gl, "glColor4f", f2.appendParameterTypes(float.class, float.class));
        glTex = l.findStatic(gl, "glTexCoord2f", f2);
        glVertex = l.findStatic(gl, "glVertex3f", f2.appendParameterTypes(float.class));
    }

    // ------------------------------------------------------------------ hotbar (GuiIngame.renderTooltip)

    private int rects;
    private boolean hotbarMoved;
    private float shown = -1;
    private long shownAt;

    /** renderTooltip is starting. */
    public void hotbarStart() {
        rects = 0;
        hotbarMoved = false;
    }

    /** renderTooltip is about to draw a texture: the second is the selection box. */
    public void hotbarRect() {
        if (++rects != 2 || hotbarBroken || slides.isEmpty()) return;
        try {
            Object mc = minecraft.get();
            Object player = m.get("Minecraft#thePlayer", mc);
            if (player == null) return;
            int slot = (Integer) m.get("InventoryPlayer#currentItem", m.get("EntityPlayer#inventory", player));
            long now = System.currentTimeMillis();
            float target = slot * 20;
            if (shown < 0) shown = target;
            else shown += (target - shown) * (float) (1 - Math.exp(-(now - shownAt) * SLIDE_PER_MS));
            if (Math.abs(target - shown) < 0.2f) shown = target;
            shownAt = now;
            if (shown == target) return;
            m.callStatic("GlStateManager#pushMatrix");
            hotbarMoved = true;   // popped by hotbarDone() even if the translate fails
            m.callStatic("GlStateManager#translate(FFF)V", shown - target, 0f, 0f);
        } catch (RuntimeException e) {
            hotbarBroken = true;
            log.error("hotbar slide failed", e);
        }
    }

    /** The selection box is drawn (or renderTooltip ended). */
    public void hotbarDone() {
        if (!hotbarMoved) return;
        hotbarMoved = false;
        m.callStatic("GlStateManager#popMatrix");
    }

    // ------------------------------------------------------------------ hitboxes (RenderManager.renderDebugBoundingBox)

    private Integer boxColor;

    /** A hitbox is about to be drawn for {@code entity}. */
    public void boxStart(Object entity) {
        boxColor = null;
        if (boxesBroken || hitboxes.isEmpty()) return;
        try {
            Object who = entity;
            if (arrows() && m.cls("EntityArrow").isInstance(entity)) who = m.get("EntityArrow#shootingEntity", entity);   // an arrow: its shooter's colour
            if (!m.cls("EntityPlayer").isInstance(who)) return;
            UUID id = (UUID) m.call("Entity#getUniqueID", who);
            for (Function<UUID, Integer> f : hitboxes) {
                boxColor = f.apply(id);
                break;
            }
        } catch (RuntimeException e) {
            boxesBroken = true;
            log.error("hitbox colours failed", e);
        }
    }

    public void boxEnd() { boxColor = null; }

    private Boolean arrows;

    /** Whether this client has arrows that know their shooter (checked once). */
    private boolean arrows() {
        if (arrows == null) {
            try {
                m.field("EntityArrow#shootingEntity");
                arrows = true;
            } catch (RuntimeException e) {
                arrows = false;
                log.warn("arrow hitboxes stay white: " + e.getMessage());
            }
        }
        return arrows;
    }

    /** RenderGlobal.drawOutlinedBoundingBox: args {box, r, g, b, a}; the white outline takes the colour. */
    public void outline(Object[] args) {
        Integer c = boxColor;
        if (c == null) return;
        if ((Integer) args[1] != 255 || (Integer) args[2] != 255 || (Integer) args[3] != 255) return;
        args[1] = (c >> 16) & 0xFF;
        args[2] = (c >> 8) & 0xFF;
        args[3] = c & 0xFF;
    }
}
