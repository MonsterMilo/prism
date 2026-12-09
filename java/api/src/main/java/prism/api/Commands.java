package prism.api;

import java.util.List;

import prism.api.command.Command;
import prism.api.command.CommandHandler;

/**
 * Chat commands. A message typed as {@code /name ...} runs the command registered under that name
 * (or an alias) instead of going to the server. Messages whose first word isn't a registered
 * command are sent as usual, so server commands keep working.
 *
 * <p>If two plugins register the same name, the first one keeps it; every command can also be
 * typed as {@code /pluginid:name}. {@code /prism} belongs to Prism ({@code /prism help} lists
 * every command). Commands are removed when the plugin is disabled.
 */
public interface Commands {
    /** Registers a command. Unregister early with the returned subscription. */
    Subscription register(Command command);

    /** Shortcut for a command with only a name, a description and a handler. */
    default Subscription register(String name, String description, CommandHandler handler) {
        return register(Command.builder(name).description(description).executes(handler).build());
    }

    /** Every command currently registered, by every plugin and Prism itself. */
    List<Command> all();

    /**
     * Runs a Prism command as if the player typed it ({@code "/req Lighthouse"}, {@code "/map-queue:req ..."}).
     * Returns false when no plugin has that command (nothing is sent; server commands go through
     * {@link Game#sendChat}) or when it refused (its error shows in chat). Call on the client thread.
     */
    default boolean run(String message) { return false; }
}
