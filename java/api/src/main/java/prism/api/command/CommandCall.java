package prism.api.command;

import java.util.List;

/** One run of a command: what was typed, and how to answer. */
public interface CommandCall {
    Command command();

    /** The word that was typed (the name, an alias, or {@code plugin:name}), without the slash. */
    String label();

    /**
     * The arguments, split on spaces. Text in double quotes is one argument:
     * {@code /msg "two words" x} gives {@code [two words, x]}.
     */
    List<String> args();

    /** Argument {@code i}, or throws the usage error if there aren't that many. */
    String arg(int i) throws CommandException;

    /** Everything typed after the label, as is. */
    String rawArgs();

    /** Shows a line in Prism's chat style ({@link prism.api.Game#say(String)}). Supports {@code §} colour codes. */
    void reply(String message);

    /** Shows a red line in Prism's chat style. */
    void error(String message);
}
