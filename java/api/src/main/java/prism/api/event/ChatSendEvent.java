package prism.api.event;

/**
 * The player is sending a chat message or a server command. Runs on the client thread.
 * Cancel to keep it from the server, or {@link #setMessage(String)} to change it.
 * Prism commands and {@link prism.api.Game#sendChat(String)} don't raise this.
 */
public final class ChatSendEvent extends Cancellable {
    private String message;

    public ChatSendEvent(String message) { this.message = message; }

    /** The text, e.g. {@code "hi"} or {@code "/play bedwars_eight_one"}. */
    public String message() { return message; }

    public void setMessage(String message) {
        if (message == null || message.isEmpty()) throw new IllegalArgumentException("use cancel() to drop a message");
        this.message = message;
    }
}
