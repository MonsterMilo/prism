package prism.api.command;

import java.util.List;

/**
 * Suggestions for Tab in chat. {@code args} are the words typed after the command name; the last
 * one is the word being completed (it can be ""). Return whole words; Prism keeps the ones that
 * start with what was typed.
 */
@FunctionalInterface
public interface CommandCompleter {
    List<String> complete(List<String> args);
}
