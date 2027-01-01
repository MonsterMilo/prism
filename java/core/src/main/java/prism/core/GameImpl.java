package prism.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import prism.api.Draw;
import prism.api.Game;
import prism.api.Logger;
import prism.api.chat.Button;

final class GameImpl implements Game {
    private final String mappings;
    private final ClassLoader loader;
    private final Logger log = CoreLog.forSource("game");

    // resolved on first chat()
    private Field ingameGui;
    private Method getChat, printChat;
    private Constructor<?> textComponent;
    private boolean resolved, broken;

    private final DrawImpl draw;
    private final prism.core.game.GameData data;
    private volatile ChatService chatService;

    GameImpl(String mappings, ClassLoader loader) {
        this.mappings = mappings;
        this.loader = loader;
        this.draw = new DrawImpl(mappings, loader);
        this.data = new prism.core.game.GameData(mappings, loader, ClientThread::minecraft, log, this::onClientThread);
    }

    // ------------------------------------------------------------------ game data

    // One snapshot per game tick, shared by every plugin: the game only changes these once a tick, and
    // building them is a lot of reflection. A new world or player starts fresh at once.
    private final Memo<prism.api.game.LocalPlayer> player = new Memo<>();
    private final Memo<prism.api.game.World> world = new Memo<>();
    private final Memo<java.util.List<prism.api.game.TabEntry>> tab = new Memo<>();

    @Override public prism.api.game.LocalPlayer player() { return player.get(onClientThread()::player); }

    @Override public prism.api.game.World world() { return world.get(onClientThread()::world); }

    @Override public java.util.List<prism.api.game.TabEntry> tabList() { return tab.get(onClientThread()::tabList); }

    /** A value kept for the rest of this tick, in this world. Client thread only. */
    private final class Memo<T> {
        private long tick = -1;
        private Object in;
        private T value;

        T get(java.util.function.Supplier<T> read) {
            long now = ClientThread.ticks();
            Object here = data.identity();
            if (now != tick || here != in || !ClientThread.clientThreadKnown()) {
                value = read.get();
                tick = now;
                in = here;
            }
            return value;
        }

        void forget() { tick = -1; }
    }

    @Override public prism.api.game.Sidebar sidebar() { return onClientThread().sidebar(); }

    @Override public prism.api.game.TabEntry tabEntry(String name) { return name == null ? null : onClientThread().tabEntry(name); }

    @Override public java.util.Map<String, Integer> belowNames() { return onClientThread().belowNames(); }

    @Override public prism.api.screen.Container container() { return onClientThread().container(); }

    /** For the menu hooks: a screen's chest menu, or null. */
    prism.core.game.MenuSnap containerOf(Object screen) { return data.containerOf(screen); }

    private prism.core.game.GameData onClientThread() {
        if (ClientThread.clientThreadKnown() && !ClientThread.isClientThread()) {
            throw new IllegalStateException("game data is read on the client thread: use it in an event handler "
                    + "or a scheduler task");
        }
        return data;
    }

    // ------------------------------------------------------------------ name colours

    /** Lower-case name -> the colour code the game shows it in, read from the tab list. */
    private volatile java.util.Map<String, Character> colours = java.util.Collections.emptyMap();
    private volatile long coloursAt;

    @Override
    public String name(String player) {
        if (player == null || player.isEmpty()) return "";
        String key = player.toLowerCase(java.util.Locale.ROOT);
        if (ClientThread.isClientThread()) readColours(colours.containsKey(key) ? 1000 : 50);   // someone new: look again soon
        Character c = colours.get(key);
        return "\u00a7" + (c == null ? 'f' : c) + player;
    }

    void readColours() { readColours(1000); }

    /** Reads everyone's colour, at most once per {@code every} ms. Runs on the client thread (each tick, and from name()). */
    private void readColours(long every) {
        long now = System.currentTimeMillis();
        if (now - coloursAt < every) return;
        coloursAt = now;
        try {
            java.util.Map<String, Character> fresh = new java.util.HashMap<>();
            for (prism.api.game.TabEntry e : tabList()) {
                if (e.name() == null) continue;
                char c = e.team() == null ? 0 : e.team().color();
                if (!colour(c)) c = colourBefore(e.displayName(), e.name());
                if (colour(c)) fresh.put(e.name().toLowerCase(java.util.Locale.ROOT), c);
            }
            colours = fresh;
        } catch (RuntimeException ignored) {   // no world yet, or this client hides the tab list: white names
        }
    }

    private static boolean colour(char c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'); }

    /** The last colour code before {@code name} in the tab list's text for them (0: none). */
    static char colourBefore(String display, String name) {
        if (display == null) return 0;
        int at = display.indexOf(name);
        if (at < 0) return 0;
        char last = 0;
        for (int i = 0; i + 1 < at; i++) {
            if (display.charAt(i) != '\u00a7') continue;
            char c = Character.toLowerCase(display.charAt(i + 1));
            if (colour(c)) last = c;
            else if (c == 'r') last = 0;
        }
        return last;
    }

    @Override public Draw draw() { return draw; }

    void chatService(ChatService s) { this.chatService = s; }

    private volatile prism.core.game.ChatBoxImpl chatBox;

    void chatBox(prism.core.game.ChatBoxImpl box) { this.chatBox = box; }

    @Override public prism.api.chat.ChatBox chatBox() { return chatBox; }

    @Override public prism.api.Visuals visuals() { return chatBox; }

    private volatile prism.core.game.ControlsImpl controls;
    private volatile prism.api.game.Controls coreControls;

    void controls(prism.core.game.ControlsImpl c) {
        this.controls = c;
        if (c != null) c.slotChanged(player::forget);   // player() shows the new slot within the same tick
        this.coreControls = c == null ? null : c.forOwner(this);
    }

    prism.core.game.ControlsImpl controlsImpl() { return controls; }

    @Override public prism.api.game.Controls controls() { return coreControls; }

    /** An ItemStack as a plugin's item, for the controls' menus. */
    prism.api.game.Item itemOf(Object stack) { return data.itemOf(stack); }

    /** Throws off the client thread (once it's known). */
    void checkClientThread() { onClientThread(); }

    @Override
    public void sendChat(String message) {
        ChatService s = chatService;
        if (s == null) throw new IllegalStateException("chat isn't ready yet");
        s.send(message);
    }

    DrawImpl drawImpl() { return draw; }

    @Override public String mappings() { return mappings; }

    @Override public ClassLoader classLoader() { return loader; }

    @Override public Class<?> gameClass(String mcp, String vanilla) throws ClassNotFoundException {
        if (mcp == null) throw new NullPointerException("mcp");
        String name = mcp;
        if (prism.core.game.Remap.vanilla(mappings)) {
            if (vanilla != null) name = vanilla;
            else {
                try {
                    name = prism.core.game.Remap.cls(mappings, mcp);
                } catch (IllegalArgumentException e) {
                    throw new ClassNotFoundException(mcp + " (give its vanilla name too)");
                }
            }
        }
        return Class.forName(name, false, loader);
    }

    @Override public String member(String mcp, String srg, String vanilla) {
        switch (mappings) {
            case "srg": return srg != null ? srg : mcp;
            case "notch": return vanilla != null ? vanilla : mcp;
            default: return mcp;
        }
    }

    @Override public java.lang.reflect.Field field(Class<?> owner, String mcp, String srg, String vanilla)
            throws NoSuchFieldException {
        String name = member(mcp, srg, vanilla);
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name + " (" + mcp + ")");
    }

    @Override public java.lang.reflect.Method method(Class<?> owner, String mcp, String srg, String vanilla,
            Class<?>... params) throws NoSuchMethodException {
        String name = member(mcp, srg, vanilla);
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(owner.getName() + "." + name + " (" + mcp + ")");
    }

    @Override
    public void chat(String message) {
        ClientThread.run(() -> printNow(message, null, null));
    }

    @Override
    public void chat(String message, String hover) {
        ClientThread.run(() -> printNow(message, hover, null));
    }

    @Override
    public void chat(String message, String hover, Button... buttons) {
        List<Button> list = new ArrayList<>();
        if (buttons != null) for (Button b : buttons) if (b != null) list.add(b);
        ClientThread.run(() -> printNow(message, hover, list));
    }

    private void printNow(String message, String hover, List<Button> buttons) {
        if (!resolve()) {
            log.info("(chat) " + message);
            return;
        }
        try {
            Object mc = ClientThread.minecraft();
            Object gui = mc == null ? null : ingameGui.get(mc);
            if (gui == null) {   // still loading: no HUD yet
                log.info("(chat, no HUD yet) " + message);
                return;
            }
            Object line = textComponent.newInstance(message);
            if (hover != null && !hover.isEmpty()) hover(line, hover);
            if (buttons != null && !buttons.isEmpty()) line = buttons(line, message, hover, buttons);
            printChat.invoke(getChat.invoke(gui), line);
        } catch (Exception e) {
            log.error("chat failed", e);
        }
    }

    private Method getStyle, setHover;
    private Constructor<?> hoverNew;
    private Object showText;
    private boolean hoverBroken;

    /**
     * line.getChatStyle().setChatHoverEvent(new HoverEvent(SHOW_TEXT, new ChatComponentText(text))).
     * Found by their types, so it's the same on every client; without them the line shows plain.
     */
    private void hover(Object line, String text) {
        if (hoverBroken) return;
        try {
            if (hoverNew == null) {
                Class<?> component = printChat.getParameterTypes()[0];
                if (getStyle == null) getStyle = findGetStyle(component);
                Class<?> style = getStyle.getReturnType();
                for (Method m : style.getMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 1 && m.getReturnType() == style && p[0].getName().equals(hoverName())) setHover = m;
                }
                if (setHover == null) throw new NoSuchMethodException("setChatHoverEvent");
                Class<?> event = setHover.getParameterTypes()[0];
                for (Constructor<?> c : event.getConstructors()) {
                    Class<?>[] p = c.getParameterTypes();
                    if (p.length == 2 && p[0].isEnum() && p[1] == component) {
                        for (Object k : p[0].getEnumConstants()) if (((Enum<?>) k).name().equals("SHOW_TEXT")) showText = k;
                        hoverNew = c;
                    }
                }
                if (hoverNew == null || showText == null) throw new NoSuchMethodException("HoverEvent(SHOW_TEXT, component)");
            }
            setHover.invoke(getStyle.invoke(line), hoverNew.newInstance(showText, textComponent.newInstance(text)));
        } catch (Throwable t) {
            hoverBroken = true;
            log.error("chat hover text not available", t);
        }
    }

    /** IChatComponent.getChatStyle(), by its return type. */
    private Method findGetStyle(Class<?> component) throws NoSuchMethodException {
        for (Method m : component.getMethods()) {
            if (m.getParameterTypes().length == 0 && !m.getReturnType().isPrimitive() && m.getReturnType().getName().equals(styleName())) return m;
        }
        throw new NoSuchMethodException("getChatStyle");
    }

    private Method appendSibling, setClick;
    private Constructor<?> clickNew;
    private Object runCommand;
    private boolean clickBroken;

    /**
     * line.appendSibling(" " + button) for each button, with its own hover and
     * setChatClickEvent(new ClickEvent(RUN_COMMAND, command)). Found by their types, so it's the same
     * on every client; without them the buttons show as plain text.
     */
    private Object buttons(Object line, String message, String hover, List<Button> buttons) throws Exception {
        if (!clickBroken) {
            try {
                if (clickNew == null) findClick();
                for (Button b : buttons) {
                    Object part = textComponent.newInstance(" " + b.text());
                    // a sibling takes on the line's hover unless it has its own
                    if (b.hover() != null && !b.hover().isEmpty()) hover(part, b.hover());
                    setClick.invoke(getStyle.invoke(part), clickNew.newInstance(runCommand, b.command()));
                    appendSibling.invoke(line, part);
                }
                return line;
            } catch (Throwable t) {
                clickBroken = true;
                log.error("chat buttons not available", t);
            }
        }
        // no buttons on this client: their text is still on the line
        StringBuilder text = new StringBuilder(message);
        for (Button b : buttons) text.append(' ').append(b.text());
        Object plain = textComponent.newInstance(text.toString());
        if (hover != null && !hover.isEmpty()) hover(plain, hover);
        return plain;
    }

    /** IChatComponent.appendSibling, ChatStyle.setChatClickEvent and ClickEvent(RUN_COMMAND, String), by their types. */
    private void findClick() throws Exception {
        Class<?> component = printChat.getParameterTypes()[0];
        for (Method m : component.getMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 1 && p[0] == component && m.getReturnType() == component) appendSibling = m;
        }
        if (appendSibling == null) throw new NoSuchMethodException("appendSibling");
        if (getStyle == null) getStyle = findGetStyle(component);
        Class<?> style = getStyle.getReturnType();
        for (Method m : style.getMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (p.length != 1 || m.getReturnType() != style) continue;
            for (Constructor<?> c : p[0].getConstructors()) {
                Class<?>[] cp = c.getParameterTypes();
                if (cp.length != 2 || !cp[0].isEnum() || cp[1] != String.class) continue;
                for (Object k : cp[0].getEnumConstants()) if (((Enum<?>) k).name().equals("RUN_COMMAND")) {
                    runCommand = k;
                    clickNew = c;
                    setClick = m;
                }
            }
        }
        if (clickNew == null) throw new NoSuchMethodException("ClickEvent(RUN_COMMAND, command)");
    }

    private String styleName() { return "notch".equals(mappings) ? "ez" : "net.minecraft.util.ChatStyle"; }

    private String hoverName() { return "notch".equals(mappings) ? "ew" : "net.minecraft.event.HoverEvent"; }

    /** Minecraft.ingameGUI -> GuiIngame.getChatGUI() -> GuiNewChat.printChatMessage(new ChatComponentText(s)) */
    private synchronized boolean resolve() {
        if (resolved || broken) return resolved;
        try {
            Class<?> mc = ClientThread.minecraftClass();
            String[] n = names();
            Class<?> chatText = Class.forName(n[3], false, loader);
            Class<?> component = Class.forName(n[4], false, loader);
            ingameGui = field(mc, n[0]);
            getChat = method(ingameGui.getType(), n[1]);
            printChat = getChat.getReturnType().getMethod(n[2], component);
            textComponent = chatText.getConstructor(String.class);
            resolved = true;
        } catch (Throwable t) {
            broken = true;
            log.error("chat not available for " + mappings + " names", t);
        }
        return resolved;
    }

    private String[] names() {
        switch (mappings) {
            case "srg":
                return new String[] {"field_71456_v", "func_146158_b", "func_146227_a",
                        "net.minecraft.util.ChatComponentText", "net.minecraft.util.IChatComponent"};
            case "notch":   // vanilla 1.8.9
                return new String[] {"q", "d", "a", "fa", "eu"};
            default:        // mcp (Lunar)
                return new String[] {"ingameGUI", "getChatGUI", "printChatMessage",
                        "net.minecraft.util.ChatComponentText", "net.minecraft.util.IChatComponent"};
        }
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Method method(Class<?> c, String name) throws NoSuchMethodException {
        Method m = c.getDeclaredMethod(name);
        m.setAccessible(true);
        return m;
    }
}
