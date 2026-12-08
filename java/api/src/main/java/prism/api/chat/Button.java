package prism.api.chat;

/**
 * A button at the end of a chat line ({@link prism.api.Game#chat(String, String, Button...)}): its
 * text, what shows when the mouse is over it, and the command it runs when clicked, as if the
 * player typed it (a Prism command runs, anything else goes to the server).
 */
public final class Button {
    private final String text, hover, command;

    private Button(String text, String hover, String command) {
        if (text == null || text.isEmpty()) throw new IllegalArgumentException("a button needs text");
        if (command == null || command.isEmpty()) throw new IllegalArgumentException("a button needs a command");
        if (!command.startsWith("/")) throw new IllegalArgumentException("a button's command starts with /");
        this.text = text;
        this.hover = hover;
        this.command = command;
    }

    /**
     * A button: {@code text} (e.g. {@code "§a[Claim]"}), {@code hover} shown when the mouse is over
     * it (null: none), {@code command} run when it's clicked. The command starts with {@code /}.
     *
     * @throws IllegalArgumentException if text or command is empty, or the command doesn't start with {@code /}
     */
    public static Button of(String text, String hover, String command) { return new Button(text, hover, command); }

    public String text() { return text; }

    /** What shows when the mouse is over it; null if nothing. */
    public String hover() { return hover; }

    public String command() { return command; }

    @Override public String toString() { return text + " (" + command + ")"; }
}
