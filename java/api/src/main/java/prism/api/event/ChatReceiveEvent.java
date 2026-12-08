package prism.api.event;

/**
 * The server sent a chat message, a system message or an action bar text. Runs on the client
 * thread, before the game shows it. Cancel to hide it, or {@link #replace(String)} it.
 * Messages from {@link prism.api.Game#chat(String)} don't raise this.
 */
public final class ChatReceiveEvent extends Cancellable {
    public enum Type {
        /** Player chat. */
        CHAT,
        /** Server messages (most Hypixel messages are this type). */
        SYSTEM,
        /** The line above the hotbar. */
        ACTION_BAR
    }

    private final Type type;
    private final String message, formatted;
    private final Object component;
    private final boolean byPrism;
    private String replacement;

    public ChatReceiveEvent(Type type, String message, String formatted, Object component) {
        this(type, message, formatted, component, false);
    }

    public ChatReceiveEvent(Type type, String message, String formatted, Object component, boolean byPrism) {
        this.byPrism = byPrism;
        this.type = type;
        this.message = message;
        this.formatted = formatted;
        this.component = component;
    }

    public Type type() { return type; }

    /**
     * True when this is the server showing a message that Prism or a plugin sent with
     * {@link prism.api.Game#sendChat(String)}, like an automatic party chat line ({@code /pc ...}),
     * not one you typed. Each sent message marks one line: the next one within 15 seconds that ends
     * in {@code ": " + text} with your name before it.
     */
    public boolean byPrism() { return byPrism; }

    /** The text without colour codes, e.g. {@code "[MVP+] Steve: hi"}. */
    public String message() { return message; }

    /** The text with {@code §} colour codes. */
    public String formatted() { return formatted; }

    /** The game's chat component (IChatComponent), for hover and click data. */
    public Object component() { return component; }

    /** Shows this text instead ({@code §} colour codes allowed). Click and hover actions are dropped. */
    public void replace(String formattedText) {
        if (formattedText == null) throw new IllegalArgumentException("use cancel() to hide a message");
        this.replacement = formattedText;
    }

    /** The replacement text, or null if not replaced. */
    public String replacement() { return replacement; }

    private java.util.List<java.util.function.UnaryOperator<String>> edits;

    /**
     * Changes the text of each part of the message (given with its {@code §} colour codes), keeping
     * the parts' click and hover actions, unlike {@link #replace(String)}. Return the text unchanged
     * for parts that stay. Edits from several handlers run in turn.
     */
    public void edit(java.util.function.UnaryOperator<String> edit) {
        if (edit == null) throw new IllegalArgumentException("edit");
        if (edits == null) edits = new java.util.ArrayList<>();
        edits.add(edit);
    }

    /** The edits asked for, in order (empty for none). */
    public java.util.List<java.util.function.UnaryOperator<String>> edits() {
        return edits == null ? java.util.Collections.emptyList() : java.util.Collections.unmodifiableList(edits);
    }
}
