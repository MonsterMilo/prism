package prism.api.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A chat command typed as {@code /name args...}. Prism runs it on the client thread and never
 * sends it to the server. Build one with {@link #builder(String)} and register it with
 * {@link prism.api.PluginContext#commands()}.
 *
 * <pre>{@code
 * ctx.commands().register(Command.builder("hello")
 *         .alias("hi")
 *         .description("Says hello")
 *         .usage("<name>")
 *         .executes(call -> call.reply("Hello, " + call.arg(0)))
 *         .build());
 * }</pre>
 */
public final class Command {
    private final String name;
    private final List<String> aliases;
    private final String description;
    private final String usage;
    private final CommandHandler handler;
    private final CommandCompleter completer;

    private Command(Builder b) {
        this.name = b.name;
        this.aliases = Collections.unmodifiableList(new ArrayList<>(b.aliases));
        this.description = b.description;
        this.usage = b.usage;
        this.handler = b.handler;
        this.completer = b.completer;
    }

    public static Builder builder(String name) { return new Builder(name); }

    /** Lowercase, without the slash. */
    public String name() { return name; }

    public List<String> aliases() { return aliases; }

    /** One line for help, "" if none. */
    public String description() { return description; }

    /** Arguments shown after the name in help and usage errors, e.g. {@code "<player> [mode]"}; "" if none. */
    public String usage() { return usage; }

    public CommandHandler handler() { return handler; }

    /** Tab suggestions, or null: then Prism guesses from {@link #usage()} (choices, and player names). */
    public CommandCompleter completer() { return completer; }

    @Override
    public String toString() { return "/" + name; }

    static String checkName(String name) {
        if (name == null) throw new IllegalArgumentException("command name is null");
        String n = name.startsWith("/") ? name.substring(1) : name;
        n = n.toLowerCase(Locale.ROOT);
        if (!n.matches("[a-z0-9][a-z0-9_-]*")) {
            throw new IllegalArgumentException("bad command name '" + name + "': use letters, digits, - or _");
        }
        return n;
    }

    public static final class Builder {
        private final String name;
        private final List<String> aliases = new ArrayList<>();
        private String description = "";
        private String usage = "";
        private CommandHandler handler;
        private CommandCompleter completer;

        private Builder(String name) { this.name = checkName(name); }

        public Builder alias(String... names) {
            for (String a : Arrays.asList(names)) aliases.add(checkName(a));
            return this;
        }

        public Builder description(String text) {
            this.description = text == null ? "" : text;
            return this;
        }

        public Builder usage(String text) {
            this.usage = text == null ? "" : text;
            return this;
        }

        public Builder executes(CommandHandler handler) {
            this.handler = handler;
            return this;
        }

        /** What Tab suggests for the arguments. Without one, Prism guesses from the usage line. */
        public Builder completes(CommandCompleter completer) {
            this.completer = completer;
            return this;
        }

        public Command build() {
            if (handler == null) throw new IllegalStateException("command /" + name + " has no handler (executes)");
            return new Command(this);
        }
    }
}
