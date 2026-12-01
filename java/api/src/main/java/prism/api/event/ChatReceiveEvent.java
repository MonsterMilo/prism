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
    private String replacement;

    public ChatReceiveEvent(Type type, String message, String formatted, Object component) {
        this.type = type;
        this.message = message;
        this.formatted = formatted;
        this.component = component;
    }

    public Type type() { return type; }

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
}
