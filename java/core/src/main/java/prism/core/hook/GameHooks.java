package prism.core.hook;

import prism.api.event.KeyEvent;
import prism.api.event.MouseButtonEvent;
import prism.api.event.RenderOverlayEvent;
import prism.api.event.RenderWorldEvent;
import prism.api.event.TickEvent;

/** The hooks behind Prism's events. Names: MCP (Lunar) and SRG (Forge). */
public final class GameHooks {
    private GameHooks() {}

    /** Where the hooks report to. */
    public interface Target {
        <E> E post(E event);

        /** Scaled screen size {width, height} for the HUD event. */
        int[] screenSize(float partialTicks);

        /** NetworkManager.channelActive(ctx) is starting. */
        void channelActive(Object networkManager, Object ctx);

        /** Start of every client tick, on the client thread. */
        void tick();

        /** NetHandlerPlayClient.handleChat(packet). True cancels (the game doesn't show it). */
        boolean chatReceived(Object packet);

        /** EntityPlayerSP.sendChatMessage: args[0] is the message, which may be replaced. True cancels. */
        boolean chatSending(Object[] args);

        /** GuiScreen.sendChatMessage(message, addToChat): the player pressed Enter in chat. True cancels. */
        boolean chatTyped(Object screen, String message, boolean addToChat);

        /** GuiPlayerTabOverlay.renderPlayerlist: true when Prism drew the tab list (with plugins' columns) instead. */
        boolean tabList(Object overlay, int width, Object scoreboard, Object objective);

        /** Render.renderLivingLabel just drew {@code text} above {@code entity}. */
        void label(Object render, Object entity, String text, double x, double y, double z, int max);

        /** The world's blocks and entities are drawn and its depth is still there; weather is next. */
        void beforeWeather(float partialTicks);

        /** The world (entities, labels) is drawn; the hand is next. */
        void worldDrawn(float partialTicks);

        /** A menu's slots are drawn (inside the menu's own coordinates); its labels and tooltip come next. */
        default void menuDrawn(Object screen) {}

        /** A menu slot was clicked: args are {screen, slot, button, mode}; button and mode may be replaced. True cancels. */
        default boolean menuClicked(Object[] args) { return false; }
    }

    public static void register(Hooks hooks, Target t) {
        // every new connection: NetworkManager.channelActive (a Netty method, same name everywhere)
        hooks.add(Hook.head("connect", "net/minecraft/network/NetworkManager", "channelActive", "channelActive",
                "(Lio/netty/channel/ChannelHandlerContext;)V", new int[] {0, 1}, false, args -> {
                    t.channelActive(args[0], args[1]);
                    return false;
                }));

        hooks.add(Hook.head("tick", "net/minecraft/client/Minecraft", "runTick", "func_71407_l", "()V",
                new int[0], false, args -> {
                    t.tick();
                    t.post(new TickEvent());
                    return false;
                }));

        java.util.function.Predicate<Object[]> overlay = args -> {
            float pt = (Float) args[0];
            int[] size = t.screenSize(pt);
            t.post(new RenderOverlayEvent(pt, size[0], size[1]));
            return false;
        };
        hooks.add(Hook.tail("overlay", "net/minecraft/client/gui/GuiIngame", "renderGameOverlay", "func_175180_a", "(F)V",
                new int[] {1}, overlay));
        // Forge (and Lunar with Forge mods) replaces the HUD with GuiIngameForge, which overrides
        // renderGameOverlay without calling the vanilla one
        hooks.add(Hook.tail("overlay-forge", "net/minecraftforge/client/GuiIngameForge", "renderGameOverlay", "func_175180_a", "(F)V",
                new int[] {1}, overlay).optional());

        // before the weather, while the world's depth is still there (the game clears it before the
        // hand), so what's drawn here hides behind walls like the game's own name labels
        hooks.add(Hook.beforeCall("world-weather", "net/minecraft/client/renderer/EntityRenderer",
                "renderWorldPass", "func_175068_a", "(IFJ)V",
                "net/minecraft/client/renderer/EntityRenderer", "renderRainSnow", "func_78474_d", "(F)V",
                new int[] {2}, args -> {
                    t.beforeWeather((Float) args[0]);
                    return false;
                }).optional());
        hooks.add(Hook.beforeCall("world", "net/minecraft/client/renderer/EntityRenderer",
                "renderWorldPass", "func_175068_a", "(IFJ)V",
                "net/minecraft/client/renderer/EntityRenderer", "renderHand", "func_78476_b", "(FI)V",
                new int[] {2}, args -> {
                    t.worldDrawn((Float) args[0]);
                    t.post(new RenderWorldEvent((Float) args[0]));
                    return false;
                }));

        // all keybind input while playing goes through here; mouse buttons come as button - 100
        java.util.Set<Integer> cancelledPresses = java.util.concurrent.ConcurrentHashMap.newKeySet();
        hooks.add(Hook.head("input", "net/minecraft/client/settings/KeyBinding", "setKeyBindState", "func_74510_a", "(IZ)V",
                new int[] {0, 1}, true, args -> {
                    int code = (Integer) args[0];
                    boolean pressed = (Boolean) args[1];
                    boolean cancel = code < 0
                            ? t.post(new MouseButtonEvent(code + 100, pressed)).isCancelled()
                            : t.post(new KeyEvent(code, pressed)).isCancelled();
                    if (cancel && pressed) cancelledPresses.add(code);
                    else cancelledPresses.remove(code);
                    return cancel;
                }));
        // right after a press the game counts it with onTick (what attack, use, hotbar keys read):
        // a cancelled press must not count either
        hooks.add(Hook.head("input-press", "net/minecraft/client/settings/KeyBinding", "onTick", "func_74507_a", "(I)V",
                new int[] {0}, true, args -> cancelledPresses.remove((Integer) args[0])));

        // server chat: called on the network thread first (the game re-queues it), then on the client thread
        hooks.add(Hook.head("chat-receive", "net/minecraft/client/network/NetHandlerPlayClient", "handleChat", "func_147251_a",
                "(Lnet/minecraft/network/play/server/S02PacketChat;)V", new int[] {1}, true,
                args -> t.chatReceived(args[0])));

        // the player pressed Enter in chat, before Forge's client commands: Prism's commands win over a
        // Forge mod that registers the same word (e.g. an older Prism mod's /prism)
        hooks.add(Hook.head("chat-command", "net/minecraft/client/gui/GuiScreen", "sendChatMessage", "func_175281_b",
                "(Ljava/lang/String;Z)V", new int[] {0, 1, 2}, true,
                args -> t.chatTyped(args[0], (String) args[1], (Boolean) args[2])).optional());

        // the tab list: Prism draws it itself (like the game, plus plugins' columns) while a column has something
        hooks.add(Hook.head("tab-list", "net/minecraft/client/gui/GuiPlayerTabOverlay", "renderPlayerlist", "func_175249_a",
                "(ILnet/minecraft/scoreboard/Scoreboard;Lnet/minecraft/scoreboard/ScoreObjective;)V", new int[] {0, 1, 2, 3}, true,
                args -> t.tabList(args[0], (Integer) args[1], args[2], args[3])));

        // name tags: after the game draws a label, plugins' lines go above a player's name
        hooks.add(Hook.tail("name-tag", "net/minecraft/client/renderer/entity/Render", "renderLivingLabel", "func_147906_a",
                "(Lnet/minecraft/entity/Entity;Ljava/lang/String;DDDI)V", new int[] {0, 1, 2, 3, 5, 7, 9}, args -> {
                    t.label(args[0], args[1], (String) args[2], (Double) args[3], (Double) args[4], (Double) args[5], (Integer) args[6]);
                    return false;
                }));

        // chest menus: marks over their slots (before the menu's labels and tooltip), and their clicks
        hooks.add(Hook.beforeCall("menu-draw", "net/minecraft/client/gui/inventory/GuiContainer", "drawScreen", "func_73863_a", "(IIF)V",
                "net/minecraft/client/gui/inventory/GuiContainer", "drawGuiContainerForegroundLayer", "func_146979_b", "(II)V",
                new int[] {0}, args -> {
                    t.menuDrawn(args[0]);
                    return false;
                }).optional());
        hooks.add(Hook.head("menu-click", "net/minecraft/client/gui/inventory/GuiContainer", "handleMouseClick", "func_146984_a",
                "(Lnet/minecraft/inventory/Slot;III)V", new int[] {0, 2, 3, 4}, true, t::menuClicked).writeBack(2, 3).optional());

        // everything the player sends as chat or a server command (after Forge's client commands)
        hooks.add(Hook.head("chat-send", "net/minecraft/client/entity/EntityPlayerSP", "sendChatMessage", "func_71165_d",
                "(Ljava/lang/String;)V", new int[] {1}, true, t::chatSending).writeBack(0));
    }
}
