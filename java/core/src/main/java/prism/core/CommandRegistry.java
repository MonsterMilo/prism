package prism.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import prism.api.Commands;
import prism.api.Game;
import prism.api.Logger;
import prism.api.Subscription;
import prism.api.chat.Style;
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

    CommandRegistry(Game game) {
        this.game = game;
    }

    /** Lists every command in chat. */
    void help(CommandCall call) {
        call.reply("Commands");
        game.say(Style.RULE);
        List<Entry> list = new ArrayList<>(entries);
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            Command c = e.command;
            StringBuilder sb = new StringBuilder("§e").append(PREFIX).append(label(e));
            if (!c.usage().isEmpty()) sb.append(" §6").append(c.usage());
            if (!c.description().isEmpty()) sb.append(Style.DASH).append(c.description());
            if (!e.ownerId.equals("prism")) sb.append(Style.source(e.ownerName));
            game.say(Style.row(sb.toString(), i == list.size() - 1));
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
        return runIfOurs(message) != null;
    }

    /** Null when the message isn't one of our commands; else whether the command ran without an error. */
    private Boolean runIfOurs(String message) {
        if (!message.startsWith(PREFIX) || message.length() == PREFIX.length()) return null;
        String body = message.substring(PREFIX.length());
        int space = indexOfSpace(body);
        String label = (space < 0 ? body : body.substring(0, space)).toLowerCase(Locale.ROOT);
        String raw = space < 0 ? "" : body.substring(space + 1);
        Entry e = find(label);
        if (e == null) return null;
        return run(e, label, raw);
    }

    private Entry find(String label) {
        int colon = label.indexOf(':');
        if (colon > 0) {
            String owner = label.substring(0, colon), name = label.substring(colon + 1);
            for (Entry e : entries) if (e.ownerId.equals(owner) && e.answers(name)) return e;
            return null;
        }
        if (SERVER.contains(label)) return null;   // the server's own: a plugin's goes by owner:name
        for (Entry e : entries) if (e.command.name().equals(label)) return e;
        for (Entry e : entries) if (e.command.aliases().contains(label)) return e;
        return null;
    }

    /** Hypixel commands players type all the time; a plugin's command with one of these names needs its owner:name. */
    private static final java.util.Set<String> SERVER = new java.util.HashSet<>(java.util.Arrays.asList(
            "p", "party", "pc", "pl", "l", "lobby", "hub", "limbo", "play", "rejoin", "r", "reply", "msg", "w", "tell",
            "f", "friend", "g", "guild", "gc", "oc", "ac", "ch", "chat", "block", "report", "wdr", "nick", "unnick", "who",
            "locraw", "requeue", "rq", "warp", "home", "visit", "spawn"));

    private boolean run(Entry e, String label, String raw) {
        Call call = new Call(e, label, raw);
        try {
            e.command.handler().run(call);
            return true;
        } catch (CommandException ex) {
            if (ex.isUsage()) call.error("Usage: §e" + PREFIX + label + (e.command.usage().isEmpty() ? "" : " " + e.command.usage()));
            else call.error(ex.getMessage());
        } catch (Throwable t) {
            log.error(PREFIX + label + " (" + e.ownerName + ") failed", t);
            call.error("That command failed (see the log)");
        }
        return false;
    }

    // ------------------------------------------------------------------ Tab in chat

    /** Command labels ("/name", "/owner:name" when taken, and aliases) starting with {@code partial} (no slash). */
    List<String> labels(String partial) {
        String p = partial.toLowerCase(Locale.ROOT);
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (Entry e : entries) {
            String l = label(e);
            if (l.startsWith(p)) out.add(PREFIX + l);
            for (String a : e.command.aliases()) if (a.startsWith(p) && find(a) == e) out.add(PREFIX + a);
        }
        return new ArrayList<>(out);
    }

    /** Whether "/label ..." is one of ours (it isn't sent to the server). */
    boolean owns(String label) { return find(label.toLowerCase(Locale.ROOT)) != null; }

    /**
     * Suggestions for the last word of {@code body} (what follows the slash, with at least one
     * space), or null when the first word isn't one of our commands. Client thread (completers and
     * player names read game state).
     */
    List<String> complete(String body) {
        int space = indexOfSpace(body);
        if (space < 0) return null;
        Entry e = find(body.substring(0, space).toLowerCase(Locale.ROOT));
        if (e == null) return null;
        String raw = body.substring(space + 1);
        List<String> args = new ArrayList<>(split(raw));
        if (raw.isEmpty() || Character.isWhitespace(raw.charAt(raw.length() - 1))) args.add("");
        String last = args.get(args.size() - 1).toLowerCase(Locale.ROOT);
        List<String> words;
        try {
            words = e.command.completer() != null ? e.command.completer().complete(Collections.unmodifiableList(args))
                    : Usage.words(e.command.usage(), args, this::players);
        } catch (Throwable t) {
            log.error("Tab for " + PREFIX + e.command.name() + " (" + e.ownerName + ") failed", t);
            return Collections.emptyList();
        }
        java.util.TreeSet<String> out = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (words != null) for (String w : words) if (w != null && !w.isEmpty() && w.toLowerCase(Locale.ROOT).startsWith(last)) out.add(w);
        return new ArrayList<>(out);
    }

    /** Names in the tab list. */
    private List<String> players() {
        List<String> out = new ArrayList<>();
        try {
            for (prism.api.game.TabEntry t : game.tabList()) if (t.name() != null && t.name().matches("\\w{1,16}")) out.add(t.name());
        } catch (RuntimeException notInWorld) {
            // no tab list
        }
        return out;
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
        public boolean run(String message) {
            return !closed && message != null && Boolean.TRUE.equals(runIfOurs(message.trim()));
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
            if (SERVER.contains(command.name())) {
                log.warn(PREFIX + command.name() + " is a server command; " + name + "'s is " + PREFIX + id + ":" + command.name());
            }
            for (String alias : command.aliases()) {
                if (SERVER.contains(alias)) log.warn(PREFIX + alias + " is a server command, so " + name + "'s alias " + alias + " doesn't answer");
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
        public void reply(String message) { game.say(message); }

        @Override
        public void error(String message) { game.say("§c" + message); }

        /** A reply with text shown when the mouse is over it. */
        void reply(String message, String hover) { game.say(message, hover); }
    }

    /** Replies with hover text when the call came from here, else plainly. */
    static void reply(CommandCall call, String message, String hover) {
        if (call instanceof Call) ((Call) call).reply(message, hover);
        else call.reply(message);
    }
}
