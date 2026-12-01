package prism.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import prism.api.Commands;
import prism.api.Game;
import prism.api.Logger;
import prism.api.PluginInfo;
import prism.api.Subscription;
import prism.api.command.Command;
import prism.api.command.CommandCall;
import prism.api.command.CommandException;

/**
 * Every registered chat command. The first registration of a name owns it; every command can
 * also be typed as {@code /ownerid:name}. Names win over aliases.
 */
final class CommandRegistry {
    static final String PREFIX = "/";

    private static final class Entry {
        final Command command;
        final String ownerId, ownerName;

        Entry(Command command, String ownerId, String ownerName) {
            this.command = command;
            this.ownerId = ownerId;
            this.ownerName = ownerName;
        }

        boolean answers(String label) {
            return command.name().equals(label) || command.aliases().contains(label);
        }
    }

    private final List<Entry> entries = new CopyOnWriteArrayList<>();
    private final Game game;
    private final Logger log = CoreLog.forSource("commands");

    CommandRegistry(Game game, Supplier<List<PluginInfo>> plugins, String version) {
        this.game = game;
        Owned prism = owned("prism", "Prism");
        prism.register(Command.builder("prism")
                .description("Prism itself")
                .usage("[help|plugins|version]")
                .executes(call -> {
                    String sub = call.args().isEmpty() ? "help" : call.args().get(0).toLowerCase(Locale.ROOT);
                    switch (sub) {
                        case "help": help(call); break;
                        case "plugins": {
                            List<PluginInfo> list = plugins.get();
                            StringBuilder sb = new StringBuilder("Plugins (" + list.size() + ")");
                            for (int i = 0; i < list.size(); i++) {
                                PluginInfo p = list.get(i);
                                sb.append(i == 0 ? ": " : "§f, ").append("§f").append(p.name()).append(" §7").append(p.version());
                            }
                            call.reply(sb.toString());
                            break;
                        }
                        case "version": call.reply("Prism " + version + " §7(" + game.mappings() + " names)"); break;
                        default: throw CommandException.usage();
                    }
                })
                .build());
    }

    private void help(CommandCall call) {
        call.reply("Commands:");
        for (Entry e : entries) {
            Command c = e.command;
            StringBuilder sb = new StringBuilder("§d").append(PREFIX).append(label(e));
            if (!c.usage().isEmpty()) sb.append(" §8").append(c.usage());
            if (!c.description().isEmpty()) sb.append(" §7- ").append(c.description());
            if (!e.ownerId.equals("prism")) sb.append(" §8(").append(e.ownerName).append(")");
            game.chat(sb.toString());
        }
    }

    /** The shortest way to type this command: its name, or owner:name if another command has the name. */
    private String label(Entry e) {
        return find(e.command.name()) == e ? e.command.name() : e.ownerId + ":" + e.command.name();
    }

    Owned owned(String ownerId, String ownerName) { return new Owned(ownerId, ownerName); }

    /**
     * Runs the command if the message is one ("/name args"). Returns false if the first word isn't
     * a registered command, so the message goes to the server as usual.
     */
    boolean tryRun(String message) {
        if (!message.startsWith(PREFIX) || message.length() == PREFIX.length()) return false;
        String body = message.substring(PREFIX.length());
        int space = indexOfSpace(body);
        String label = (space < 0 ? body : body.substring(0, space)).toLowerCase(Locale.ROOT);
        String raw = space < 0 ? "" : body.substring(space + 1);
        Entry e = find(label);
        if (e == null) return false;
        run(e, label, raw);
        return true;
    }

    private Entry find(String label) {
        int colon = label.indexOf(':');
        if (colon > 0) {
            String owner = label.substring(0, colon), name = label.substring(colon + 1);
            for (Entry e : entries) if (e.ownerId.equals(owner) && e.answers(name)) return e;
            return null;
        }
        for (Entry e : entries) if (e.command.name().equals(label)) return e;
        for (Entry e : entries) if (e.command.aliases().contains(label)) return e;
        return null;
    }

    private void run(Entry e, String label, String raw) {
        Call call = new Call(e, label, raw);
        try {
            e.command.handler().run(call);
        } catch (CommandException ex) {
            if (ex.isUsage()) call.error("Usage: " + PREFIX + label + (e.command.usage().isEmpty() ? "" : " " + e.command.usage()));
            else call.error(ex.getMessage());
        } catch (Throwable t) {
            log.error(PREFIX + label + " (" + e.ownerName + ") failed", t);
            call.error("That command failed (see the log)");
        }
    }

    List<Command> all() {
        List<Command> out = new ArrayList<>();
        for (Entry e : entries) out.add(e.command);
        return Collections.unmodifiableList(out);
    }

    private static int indexOfSpace(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isWhitespace(s.charAt(i))) return i;
        return -1;
    }

    /** Splits on whitespace; "double quoted text" is one argument. */
    static List<String> split(String raw) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false, any = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                any = true;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (any) out.add(cur.toString());
                cur.setLength(0);
                any = false;
            } else {
                cur.append(c);
                any = true;
            }
        }
        if (any) out.add(cur.toString());
        return Collections.unmodifiableList(out);
    }

    /** One owner's (a plugin's, or Prism's) view: its commands go away together. */
    final class Owned implements Commands {
        private final String id, name;
        private final List<Entry> mine = new CopyOnWriteArrayList<>();
        private volatile boolean closed;

        Owned(String id, String name) {
            this.id = id;
            this.name = name;
        }

        @Override
        public Subscription register(Command command) {
            if (closed) throw new IllegalStateException("plugin is disabled");
            if (command == null) throw new IllegalArgumentException("command is null");
            Entry e = new Entry(command, id, name);
            Entry taken = find(command.name());
            if (taken != null && taken.command.name().equals(command.name())) {
                log.warn(PREFIX + command.name() + " is already " + taken.ownerName + "'s; " + name
                        + "'s is " + PREFIX + id + ":" + command.name());
            }
            entries.add(e);
            mine.add(e);
            return () -> {
                entries.remove(e);
                mine.remove(e);
            };
        }

        @Override
        public List<Command> all() { return CommandRegistry.this.all(); }

        void close() {
            closed = true;
            entries.removeAll(mine);
            mine.clear();
        }
    }

    private final class Call implements CommandCall {
        private final Entry entry;
        private final String label, raw;
        private final List<String> args;

        Call(Entry entry, String label, String raw) {
            this.entry = entry;
            this.label = label;
            this.raw = raw;
            this.args = split(raw);
        }

        @Override public Command command() { return entry.command; }
        @Override public String label() { return label; }
        @Override public List<String> args() { return args; }
        @Override public String rawArgs() { return raw; }

        @Override
        public String arg(int i) throws CommandException {
            if (i < 0 || i >= args.size()) throw CommandException.usage();
            return args.get(i);
        }

        @Override
        public void reply(String message) { game.chat("§d[" + entry.ownerName + "] §f" + message); }

        @Override
        public void error(String message) { game.chat("§d[" + entry.ownerName + "] §c" + message); }
    }
}
