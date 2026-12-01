package prism.api.command;

/** What a command does. Runs on the client thread. */
@FunctionalInterface
public interface CommandHandler {
    /**
     * @throws CommandException to show the player an error (or the usage line, see
     *         {@link CommandException#usage()}). Any other exception is logged and reported as a failure.
     */
    void run(CommandCall call) throws CommandException;
}
