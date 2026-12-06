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

        /** The HUD of a frame was drawn (ticks must be running too: see {@code HookWatch}). */
        default void frame() {}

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

        /** A chest menu slot was drawn (its item is on screen): args are {screen, slot}. Only used where menu-draw has no spot. */
        default void menuSlotDrawn(Object screen, Object slot) {}

        /** A menu slot was clicked: args are {screen, slot, button, mode}; button and mode may be replaced. True cancels. */
        default boolean menuClicked(Object[] args) { return false; }

        /** Where the chat box, hotbar and hitbox hooks go. */
        default prism.core.game.ChatBoxImpl chatBox() { return null; }

        /** The chat screen was drawn. */
        default void chatScreenDrawn(int mouseX, int mouseY) {}

        /** A click on the chat screen. True cancels. */
        default boolean chatScreenClicked(int x, int y, int button) { return false; }

        /** A key typed on the chat screen. True cancels. */
        default boolean chatScreenKey(char c, int key) { return false; }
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
            t.frame();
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
        // Lunar wraps the call above with its own: then each slot's tint goes on as the slot is drawn
        hooks.add(Hook.tail("menu-slot", "net/minecraft/client/gui/inventory/GuiContainer", "drawSlot", "func_146977_a",
                "(Lnet/minecraft/inventory/Slot;)V", new int[] {0, 1}, args -> {
                    t.menuSlotDrawn(args[0], args[1]);
                    return false;
                }).optional());
        hooks.add(Hook.head("menu-click", "net/minecraft/client/gui/inventory/GuiContainer", "handleMouseClick", "func_146984_a",
                "(Lnet/minecraft/inventory/Slot;III)V", new int[] {0, 2, 3, 4}, true, t::menuClicked).writeBack(2, 3).optional());

        chatHooks(hooks, t);

        // everything the player sends as chat or a server command (after Forge's client commands)
        hooks.add(Hook.head("chat-send", "net/minecraft/client/entity/EntityPlayerSP", "sendChatMessage", "func_71165_d",
                "(Ljava/lang/String;)V", new int[] {1}, true, t::chatSending).writeBack(0));
    }

    private static final String CHAT = "net/minecraft/client/gui/GuiNewChat", GUI_CHAT = "net/minecraft/client/gui/GuiChat",
            INGAME = "net/minecraft/client/gui/GuiIngame";

    /** The chat box (filters, faces), the chat screen, the hotbar's selection and hitbox colours. */
    private static void chatHooks(Hooks hooks, Target t) {
        prism.core.game.ChatBoxImpl box = t.chatBox();
        if (box == null) return;
        String setLine = "(Lnet/minecraft/util/IChatComponent;IIZ)V";
        hooks.add(Hook.head("chat-line", CHAT, "setChatLine", "func_146237_a", setLine, new int[] {0}, false, args -> {
            box.lineStart(args[0]);
            return false;
        }).optional());
        hooks.add(Hook.tail("chat-line-end", CHAT, "setChatLine", "func_146237_a", setLine, new int[] {0, 1}, args -> {
            box.lineEnd(args[0], args[1]);
            return false;
        }).optional());
        hooks.add(Hook.head("chat-draw", CHAT, "drawChat", "func_146230_a", "(I)V", new int[] {0, 1}, false, args -> {
            box.drawStart(args[0], (Integer) args[1]);
            return false;
        }).optional());
        // drawRect is Gui's (static): compilers name GuiNewChat or Gui as its owner
        for (String owner : new String[] {CHAT, "net/minecraft/client/gui/Gui"}) {
            hooks.add(Hook.beforeCall(owner.equals(CHAT) ? "chat-draw-rect" : "chat-draw-rect-gui", CHAT, "drawChat", "func_146230_a", "(I)V",
                    owner, "drawRect", "func_73734_a", "(IIIII)V", new int[0], args -> {
                        box.beforeRect();
                        return false;
                    }).optional().group("chat-draw-rect"));
        }
        hooks.add(Hook.beforeCall("chat-draw-text", CHAT, "drawChat", "func_146230_a", "(I)V",
                "net/minecraft/client/gui/FontRenderer", "drawStringWithShadow", "func_175063_a", "(Ljava/lang/String;FFI)I", new int[0], args -> {
                    box.beforeText();
                    return false;
                }).optional());
        hooks.add(Hook.tail("chat-draw-end", CHAT, "drawChat", "func_146230_a", "(I)V", new int[] {0}, args -> {
            box.drawEnd(args[0]);
            return false;
        }).optional());
        hooks.add(Hook.head("chat-hover", CHAT, "getChatComponent", "func_146236_a", "(II)Lnet/minecraft/util/IChatComponent;",
                new int[] {0, 1, 2}, false, args -> {
                    box.hovering(args);
                    return false;
                }).writeBack(1).optional());

        hooks.add(Hook.tail("chat-screen-draw", GUI_CHAT, "drawScreen", "func_73863_a", "(IIF)V", new int[] {1, 2}, args -> {
            t.chatScreenDrawn((Integer) args[0], (Integer) args[1]);
            return false;
        }).optional());
        hooks.add(Hook.head("chat-screen-click", GUI_CHAT, "mouseClicked", "func_73864_a", "(III)V", new int[] {1, 2, 3}, true,
                args -> t.chatScreenClicked((Integer) args[0], (Integer) args[1], (Integer) args[2])).optional());
        hooks.add(Hook.head("chat-screen-key", GUI_CHAT, "keyTyped", "func_73869_a", "(CI)V", new int[] {1, 2}, true,
                args -> t.chatScreenKey((Character) args[0], (Integer) args[1])).optional());

        String tooltip = "(Lnet/minecraft/client/gui/ScaledResolution;F)V";
        hooks.add(Hook.head("hotbar", INGAME, "renderTooltip", "func_180479_a", tooltip, new int[0], false, args -> {
            box.hotbarStart();
            return false;
        }).optional());
        hooks.add(Hook.beforeCall("hotbar-rect", INGAME, "renderTooltip", "func_180479_a", tooltip,
                INGAME, "drawTexturedModalRect", "func_73729_b", "(IIIIII)V", new int[0], args -> {
                    box.hotbarDone();
                    box.hotbarRect();
                    return false;
                }).optional());
        hooks.add(Hook.beforeCall("hotbar-after", INGAME, "renderTooltip", "func_180479_a", tooltip,
                "net/minecraft/client/renderer/GlStateManager", "enableRescaleNormal", "func_179091_B", "()V", new int[0], args -> {
                    box.hotbarDone();
                    return false;
                }).optional());
        hooks.add(Hook.tail("hotbar-end", INGAME, "renderTooltip", "func_180479_a", tooltip, new int[0], args -> {
            box.hotbarDone();
            return false;
        }).optional());

        String debugBox = "(Lnet/minecraft/entity/Entity;DDDFF)V";
        hooks.add(Hook.head("hitbox", "net/minecraft/client/renderer/entity/RenderManager", "renderDebugBoundingBox", "func_85094_b",
                debugBox, new int[] {1}, false, args -> {
                    box.boxStart(args[0]);
                    return false;
                }).optional());
        hooks.add(Hook.tail("hitbox-end", "net/minecraft/client/renderer/entity/RenderManager", "renderDebugBoundingBox", "func_85094_b",
                debugBox, new int[0], args -> {
                    box.boxEnd();
                    return false;
                }).optional());
        hooks.add(Hook.head("hitbox-outline", "net/minecraft/client/renderer/RenderGlobal", "drawOutlinedBoundingBox", "func_181563_a",
                "(Lnet/minecraft/util/AxisAlignedBB;IIII)V", new int[] {0, 1, 2, 3, 4}, false, args -> {
                    box.outline(args);
                    return false;
                }).writeBack(1, 2, 3).optional());
    }
}
