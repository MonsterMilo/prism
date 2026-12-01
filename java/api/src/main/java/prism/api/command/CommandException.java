package prism.api.command;

/** Thrown by a command to show the player a red error line. */
public class CommandException extends Exception {
    private static final long serialVersionUID = 1L;
    private final boolean usage;

    public CommandException(String message) {
        super(message);
        this.usage = false;
    }

    private CommandException() {
        super("usage");
        this.usage = true;
    }

    /** Shows "Usage: /name &lt;usage&gt;" for the command that threw it. */
    public static CommandException usage() { return new CommandException(); }

    public boolean isUsage() { return usage; }
}
