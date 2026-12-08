package prism.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import prism.api.Logger;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ChatSendEvent;
import prism.core.game.Remap;

/**
 * Chat in both directions: raises {@link ChatReceiveEvent} for server messages, runs Prism
 * commands and raises {@link ChatSendEvent} for what the player sends, and sends chat for plugins.
 * Game classes are found by type where possible; method names per mapping otherwise.
 */
final class ChatService {
    private static final ThreadLocal<Boolean> SENDING = new ThreadLocal<>();

    private final String mappings;
    private final ClassLoader loader;
    private final Bus bus;
    private final CommandRegistry commands;
    private final Logger log = CoreLog.forSource("chat");

    // S02PacketChat, resolved on the first message
    private Field componentField, typeField;
    private Method plainText, formattedText;
    private Constructor<?> textComponent;
    private boolean receiveResolved, receiveBroken;

    // Minecraft.ingameGUI -> getChatGUI() -> addToSentMessages, resolved on the first typed command
    private Field ingameField;
    private Method chatGui, addToSent;
    private boolean historyResolved, historyBroken;

    // EntityPlayerSP, resolved on the first sendChat()
    private Field playerField;
    private Method sendChatMessage;
    private boolean sendResolved, sendBroken;

    /** What Game.sendChat sent lately, to know the server's echo of it. */
    private final SentChat sent = new SentChat();
    /** Your name and shown name (client thread), to tell your echoed lines from others'. */
    private volatile java.util.function.Supplier<java.util.List<String>> myNames = java.util.Collections::emptyList;

    void myNames(java.util.function.Supplier<java.util.List<String>> names) { this.myNames = names; }

    ChatService(String mappings, ClassLoader loader, Bus bus, CommandRegistry commands) {
        this.mappings = mappings;
        this.loader = loader;
        this.bus = bus;
        this.commands = commands;
    }

    // ------------------------------------------------------------------ receiving

    /** From the hook on handleChat. True hides the message. */
    boolean received(Object packet) {
        // the game calls handleChat on the network thread first, only to re-queue it on the client thread
        if (!ClientThread.isClientThread() && ClientThread.clientThreadKnown()) return false;
        if (packet == null || !resolveReceive(packet.getClass())) return false;
        try {
            Object component = componentField.get(packet);
            if (component == null) return false;
            byte type = typeField == null ? 0 : typeField.getByte(packet);
            ChatReceiveEvent.Type t = type == 2 ? ChatReceiveEvent.Type.ACTION_BAR
                    : type == 1 ? ChatReceiveEvent.Type.SYSTEM : ChatReceiveEvent.Type.CHAT;
            String plain = (String) plainText.invoke(component);
            // servers often put colour codes inside the text itself ("§a[VIP] Name§f: hi")
            if (plain.indexOf('\u00A7') >= 0) plain = plain.replaceAll("\u00A7.", "");
            boolean byPrism = t != ChatReceiveEvent.Type.ACTION_BAR && sent.echo(plain, myNames);
            ChatReceiveEvent e = bus.post(new ChatReceiveEvent(t, plain, (String) formattedText.invoke(component), component, byPrism));
            if (e.isCancelled()) return true;
            if (e.replacement() != null) componentField.set(packet, textComponent.newInstance(e.replacement()));
            else if (!e.edits().isEmpty()) edit(component, e.edits(), 0);
        } catch (Throwable t) {
            log.error("chat event failed", t);
        }
        return false;
    }

    private Field textField;
    private Method siblings;

    /** Runs the edits on the text of the component and its parts (their styles stay). */
    private void edit(Object component, java.util.List<java.util.function.UnaryOperator<String>> edits, int depth) throws Exception {
        if (component == null || depth > 20) return;
        if (textField == null) {
            for (Field f : textComponent.getDeclaringClass().getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                    f.setAccessible(true);
                    textField = f;
                    break;
                }
            }
            Class<?> chat = Class.forName(Remap.cls(mappings, "net.minecraft.util.IChatComponent"), false, loader);
            siblings = chat.getMethod(Remap.member(mappings, "getSiblings", "func_150253_a"));
        }
        if (textComponent.getDeclaringClass().isInstance(component) && textField != null) {
            String text = (String) textField.get(component), was = text;
            for (java.util.function.UnaryOperator<String> edit : edits) text = edit.apply(text);
            if (text != null && !text.equals(was)) textField.set(component, text);
        }
        for (Object part : (java.util.List<?>) siblings.invoke(component)) edit(part, edits, depth + 1);
    }

    private synchronized boolean resolveReceive(Class<?> packetClass) {
        if (receiveResolved || receiveBroken) return receiveResolved;
        try {
            for (Field f : packetClass.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                if (componentField == null && f.getType().getName().equals(Remap.cls(mappings, "net.minecraft.util.IChatComponent"))) componentField = f;
                if (typeField == null && f.getType() == byte.class) typeField = f;
            }
            if (componentField == null) throw new NoSuchFieldException("no IChatComponent field in " + packetClass.getName());
            componentField.setAccessible(true);
            if (typeField != null) typeField.setAccessible(true);
            Class<?> component = componentField.getType();
            plainText = component.getMethod(Remap.member(mappings, "getUnformattedText", "func_150260_c"));
            formattedText = component.getMethod(Remap.member(mappings, "getFormattedText", "func_150254_d"));
            textComponent = Class.forName(Remap.cls(mappings, "net.minecraft.util.ChatComponentText"), false, loader).getConstructor(String.class);
            receiveResolved = true;
        } catch (Throwable t) {
            receiveBroken = true;
            log.error("chat events not available for " + mappings + " names", t);
        }
        return receiveResolved;
    }

    // ------------------------------------------------------------------ sending

    /** From the hook on sendChatMessage: args[0] is the message. True keeps it from the server. */
    boolean sending(Object[] args) {
        if (Boolean.TRUE.equals(SENDING.get())) return false;   // Game.sendChat: straight through
        if (!(args[0] instanceof String)) return false;
        String message = (String) args[0];
        try {
            if (commands.tryRun(message)) return true;
            ChatSendEvent e = bus.post(new ChatSendEvent(message));
            if (e.isCancelled()) return true;
            if (!e.message().equals(message)) args[0] = e.message();
        } catch (Throwable t) {
            log.error("chat send handling failed", t);
        }
        return false;
    }

    /**
     * From the hook on GuiScreen.sendChatMessage: the player pressed Enter in chat. Runs a Prism command
     * here, before Forge's client commands get a chance; true means it ran. Everything else carries on
     * to {@link #sending}.
     */
    boolean typed(Object screen, String message, boolean addToChat) {
        if (message == null || !message.startsWith(CommandRegistry.PREFIX)) return false;
        try {
            if (!commands.tryRun(message)) return false;
        } catch (Throwable t) {
            log.error("command failed", t);
            return false;
        }
        if (addToChat) addToHistory(message);   // so the up arrow still finds it
        return true;
    }

    private void addToHistory(String message) {
        if (!resolveHistory()) return;
        try {
            Object ingame = ingameField.get(ClientThread.minecraft());
            if (ingame != null) addToSent.invoke(chatGui.invoke(ingame), message);
        } catch (Throwable t) {
            log.error("adding to chat history failed", t);
        }
    }

    private synchronized boolean resolveHistory() {
        if (historyResolved || historyBroken) return historyResolved;
        try {
            Class<?> mc = ClientThread.minecraftClass();
            for (Field f : mc.getDeclaredFields()) {
                if (f.getType().getName().equals(Remap.cls(mappings, "net.minecraft.client.gui.GuiIngame"))) ingameField = f;
            }
            if (ingameField == null) throw new NoSuchFieldException("Minecraft.ingameGUI");
            ingameField.setAccessible(true);
            for (Method m : ingameField.getType().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType().getName().equals(Remap.cls(mappings, "net.minecraft.client.gui.GuiNewChat"))) chatGui = m;
            }
            if (chatGui == null) throw new NoSuchMethodException("GuiIngame.getChatGUI");
            addToSent = chatGui.getReturnType().getMethod(Remap.member(mappings, "addToSentMessages", "func_146239_a"), String.class);
            historyResolved = true;
        } catch (Throwable t) {
            historyBroken = true;
            log.error("chat history not available for " + mappings + " names", t);
        }
        return historyResolved;
    }

    /** Game.sendChat: as if the player typed it, skipping commands and ChatSendEvent. */
    void send(String message) {
        if (message == null || message.isEmpty()) throw new IllegalArgumentException("empty message");
        ClientThread.run(() -> {
            if (!resolveSend()) return;
            try {
                Object mc = ClientThread.minecraft();
                Object player = mc == null ? null : playerField.get(mc);
                if (player == null) {
                    log.warn("not in a world, can't send: " + message);
                    return;
                }
                SENDING.set(Boolean.TRUE);
                try {
                    sent.sent(message, System.currentTimeMillis());
                    sendChatMessage.invoke(player, message);
                } finally {
                    SENDING.remove();
                }
            } catch (Throwable t) {
                log.error("sending chat failed", t);
            }
        });
    }

    private synchronized boolean resolveSend() {
        if (sendResolved || sendBroken) return sendResolved;
        try {
            Class<?> playerClass = Class.forName(Remap.cls(mappings, "net.minecraft.client.entity.EntityPlayerSP"), false, loader);
            for (Field f : ClientThread.minecraftClass().getDeclaredFields()) {
                if (f.getType() == playerClass) {
                    playerField = f;
                    break;
                }
            }
            if (playerField == null) throw new NoSuchFieldException("no player field in Minecraft");
            playerField.setAccessible(true);
            sendChatMessage = playerClass.getMethod(Remap.member(mappings, "sendChatMessage", "func_71165_d"), String.class);
            sendResolved = true;
        } catch (Throwable t) {
            sendBroken = true;
            log.error("sending chat not available for " + mappings + " names", t);
        }
        return sendResolved;
    }
}
