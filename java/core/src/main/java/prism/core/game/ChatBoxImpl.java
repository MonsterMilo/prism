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
 * <li>hitboxes: the white outline of a player's hitbox is given their colour.</li>
 * </ul>
 */
public final class ChatBoxImpl implements ChatBox, Visuals {
    /** Room for a face before a line: 8 pixels and a gap. */
    static final int FACE = 9;
    private static final float SLIDE_PER_MS = 0.018f;
    private static final String PLAYER_INFO = "NetHandlerPlayClient#getPlayerInfo(Ljava/lang/String;)Lnet/minecraft/client/network/NetworkPlayerInfo;";

    private final Mapped m;
    private final Supplier<Object> minecraft;
    private final Consumer<Runnable> onClient;
    private final Logger log;
    private final List<Predicate<String>> filters = new CopyOnWriteArrayList<>();
    private final List<Function<String, String>> senders = new CopyOnWriteArrayList<>();
    private final List<Object> slides = new CopyOnWriteArrayList<>();
    private final List<Function<UUID, Integer>> hitboxes = new CopyOnWriteArrayList<>();
    private boolean linesBroken, facesBroken, hotbarBroken, boxesBroken;

    /** The drawn lines before setChatLine added a message's. */
    private Set<Object> before;
    /** The first drawn line of a message from a player, and who. */
    private final Map<Object, String> faces = new WeakHashMap<>();

    public ChatBoxImpl(String mappings, ClassLoader loader, Supplier<Object> minecraft, Consumer<Runnable> onClient, Logger log) {
        this.m = new Mapped(mappings, loader);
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
                m.call("GuiNewChat#refreshChat", chat);
            } catch (RuntimeException e) {
                linesBroken = true;
                log.error("refreshing the chat failed", e);
            }
        });
    }

    @Override
    public Subscription heads(Function<String, String> sender) {
        if (sender == null) throw new IllegalArgumentException("sender");
        senders.add(sender);
        return () -> {
            if (senders.remove(sender)) refresh();
        };
    }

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
            was.addAll(drawn);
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
            int added = 0;
            while (added < drawn.size() && !was.contains(drawn.get(added))) added++;
            if (added == 0) return;
            String text = textOf(component);
            for (Predicate<String> f : filters) {
                if (!f.test(text)) {
                    for (int i = 0; i < added; i++) drawn.remove(0);
                    return;
                }
            }
            String who = sender(text);
            if (who != null) faces.put(drawn.get(added - 1), who);
        } catch (RuntimeException e) {
            linesBroken = true;
            log.error("chat filter failed", e);
        }
    }

    private String textOf(Object component) {
        Object s = m.call("IChatComponent#getUnformattedText", component);
        return s == null ? "" : s.toString().replaceAll("\u00a7.", "");
    }

    private String sender(String text) {
        for (Function<String, String> f : senders) {
            String who = f.apply(text);
            if (who != null && !who.isEmpty()) return who;
        }
        return null;
    }

    // ------------------------------------------------------------------ faces (GuiNewChat.drawChat)

    private static final class Drawn {
        final Object line;
        final int row, alpha;
        final String who;

        Drawn(Object line, int row, int alpha, String who) {
            this.line = line;
            this.row = row;
            this.alpha = alpha;
            this.who = who;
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
        if (facesBroken || senders.isEmpty() || faces.isEmpty()) return;
        try {
            Object mc = minecraft.get();
            List<?> drawn = (List<?>) m.get("GuiNewChat#drawnChatLines", chat);
            int lines = (Integer) m.call("GuiNewChat#getLineCount", chat);
            int scroll = (Integer) m.get("GuiNewChat#scrollPos", chat);
            boolean open = (Boolean) m.call("GuiNewChat#getChatOpen", chat);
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
                String who = faces.get(line);
                if (who != null && net != null && m.call(PLAYER_INFO, net, who) == null) who = null;   // no skin: no room
                drawing.add(new Drawn(line, i, alpha, who));
            }
        } catch (RuntimeException e) {
            facesBroken = true;
            drawing.clear();
            log.error("chat faces not available", e);
        }
    }

    /** drawChat is about to draw a line's background (or its scroll bar). */
    public void beforeRect() { unmove(); }

    /** drawChat is about to draw the next line's text. */
    public void beforeText() {
        unmove();
        textSeen = true;
        if (next >= drawing.size()) return;
        Drawn d = drawing.get(next++);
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
        if (boxesBroken || hitboxes.isEmpty() || !m.cls("EntityPlayer").isInstance(entity)) return;
        try {
            UUID id = (UUID) m.call("Entity#getUniqueID", entity);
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
