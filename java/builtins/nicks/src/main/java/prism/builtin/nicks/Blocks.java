package prism.builtin.nicks;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.PluginContext;
import prism.api.Scheduler;
import prism.api.game.LocalPlayer;
import prism.api.json.Json;

/**
 * The block list: Hypixel shows a blocked player under their current name, so a nick you blocked
 * shows their real name once they drop the nick. Kept up to date from "Blocked X." / "Unblocked X."
 * lines and a hidden /block list (when you join, and every 10 minutes while a blocked nick is
 * still unnamed); a name that changed between two lists is that nick's real name. Each account
 * has its own list. With auto block on, unnamed nicks in your games are blocked for you (one
 * command every few seconds, Hypixel's /block has a cooldown) and nicks on the list come off it
 * once they're named. Everything here runs on the client thread.
 */
final class Blocks {
    static final Pattern HEADER = Pattern.compile("^[-=\\s<\\u00AB]*Blocked Players\\s*\\(Page (\\d+) of (\\d+)\\)", Pattern.CASE_INSENSITIVE);
    static final Pattern ENTRY = Pattern.compile("^\\s*\\d+\\.\\s*([A-Za-z0-9_]{1,16})\\s*$");
    static final Pattern ADDED = Pattern.compile("^Blocked ([A-Za-z0-9_]{1,16})\\.?$");
    static final Pattern REMOVED = Pattern.compile("^Unblocked ([A-Za-z0-9_]{1,16})\\.?$");
    static final Pattern EMPTY = Pattern.compile("^You (have|haven't) (no )?block", Pattern.CASE_INSENSITIVE);
    static final Pattern COOLDOWN = Pattern.compile("^Command Failed: This command is on cooldown", Pattern.CASE_INSENSITIVE);
    /** Lines of the list's reply other than the header and names: dividers, page arrows. */
    private static final Pattern FILLER = Pattern.compile("^[-=\\s]*$|^(<<|\\u00AB)|(>>|\\u00BB)$|^Page \\d+", Pattern.CASE_INSENSITIVE);

    /** How often to look while a blocked nick is unnamed (a system property for the tests). */
    static final long EVERY = Long.getLong("prism.nicks.blockList", 10 * 60_000L);
    /** A blocked nick is looked for this long; Hypixel's list keeps them, but nicks rarely last longer. */
    private static final long KEEP_LOOKING = 7L * 24 * 60 * 60_000;
    /** Hypixel's cooldown on /block list is under a second. */
    private static final long PAGE_GAP = 850, JOIN_WAIT = 3000, HIDE = 5000;
    /** Between two /block add or remove commands of ours (a system property for the tests). */
    static final long GAP = Long.getLong("prism.nicks.blockGap", 3000L);
    /** Someone you unblocked yourself isn't auto-blocked again for this long. */
    private static final long LEAVE_ALONE = 24 * 60 * 60_000L;

    interface Listener {
        /** One blocked name changed: old is new. */
        void renamed(String old, String now);

        /** Several changed at once and can't be told apart. */
        void several(List<String> old, List<String> now);

        /** Auto block blocked this nick (Hypixel said "Blocked X."). */
        default void autoBlocked(String nick) {}

        /** {@link #unblock} took them off (Hypixel said "Unblocked X."). */
        default void unblocked(String name) {}
    }

    /** One blocked player. */
    static final class Entry {
        String name;
        /** Blocked while that name was a nick, and not named yet: looked for. */
        boolean nick;
        /** Blocked by auto block. */
        boolean auto;
        long since;

        Entry(String name, boolean nick, long since) {
            this.name = name;
            this.nick = nick;
            this.since = since;
        }
    }

    /** A /block list reply being read (one line or packet at a time, over several pages). */
    private final class Reading {
        final boolean ours, fromFirst;
        final long started;
        final List<String> names = new ArrayList<>();
        final Set<Integer> seen = new HashSet<>(), asked = new HashSet<>();
        int pages;
        Scheduler.Task settle;

        Reading(boolean ours, boolean fromFirst, long started) {
            this.ours = ours;
            this.fromFirst = fromFirst;
            this.started = started;
        }

        boolean whole() {
            if (!fromFirst || changedAt >= started) return false;
            for (int p = 1; p <= pages; p++) if (!seen.contains(p)) return false;
            return true;
        }
    }

    private final PluginContext ctx;
    private final Listener listener;
    private final Path file;
    /** Per account (uuid without dashes): the list, and whether a whole list has been read yet. */
    private final Map<String, List<Entry>> lists = new HashMap<>();
    private final Set<String> read = new HashSet<>();
    /** Nicks seen this session, and the real names found for them (lowercase nick). */
    private final Set<String> nicks = new HashSet<>();
    private final Map<String, String> named = new HashMap<>();
    private Reading reading;
    private long askedAt, hideUntil, changedAt;
    private boolean joined;
    /** Auto block: on, our commands waiting their turn, and the names whose "Blocked X." / "Unblocked X." are ours. */
    boolean auto;
    private final java.util.ArrayDeque<String> commands = new java.util.ArrayDeque<>();
    private final Map<String, Long> ours = new HashMap<>(), leaveAlone = new HashMap<>();
    private final Set<String> autoAdding = new HashSet<>(), unblocking = new HashSet<>();
    private String lastCommand;
    private long lastCommandAt, nextCommandAt;
    private boolean retried, sending;

    Blocks(PluginContext ctx, Listener listener) {
        this.ctx = ctx;
        this.listener = listener;
        this.file = ctx.dataFolder().resolve("blocks.json");
        load();
    }

    void seen(String nick) { nicks.add(nick.toLowerCase(Locale.ROOT)); }

    void named(String nick, String real) { named.put(nick.toLowerCase(Locale.ROOT), real); }

    /** True if on this account's block list, false if not (a whole list was read), null if not known yet. */
    Boolean blocked(String name) {
        String account = account();
        if (account == null || !read.contains(account)) return null;
        for (Entry e : list()) if (e.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    /** Auto block: blocks a nick nobody could name, unless it's known blocked or you unblocked it lately. */
    boolean autoBlock(String nick) {
        String key = nick.toLowerCase(Locale.ROOT);
        Long left = leaveAlone.get(key);
        if (!auto || Boolean.TRUE.equals(blocked(nick)) || autoAdding.contains(key) || (left != null && left > System.currentTimeMillis())) return false;
        autoAdding.add(key);
        command("/block add " + nick, key);
        return true;
    }

    /**
     * You asked to unblock someone (/unblock, the button on an auto block line): a block of ours not
     * sent yet is dropped, else /block remove goes, and auto block leaves them alone for a day.
     */
    void unblock(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        leaveAlone.put(key, System.currentTimeMillis() + LEAVE_ALONE);
        if (commands.remove("/block add " + name)) {   // not sent yet: nothing to undo
            autoAdding.remove(key);
            ours.remove(key);
            listener.unblocked(name);
            return;
        }
        unblocking.add(key);
        command("/block remove " + name, key);
    }

    /** A nick was named: if it's on the list as a nick (blocked by hand or auto), it comes off. */
    void unblockNamed(String nick, String real) {
        if (!auto) return;
        String key = nick.toLowerCase(Locale.ROOT);
        if (commands.remove("/block add " + nick)) {   // not sent yet: not needed now
            autoAdding.remove(key);
            ours.remove(key);
            return;
        }
        for (Entry e : list()) {
            if (!e.name.equalsIgnoreCase(nick) || !(e.nick || e.auto)) continue;
            command("/block remove " + e.name, e.name.toLowerCase(Locale.ROOT));
            return;
        }
    }

    /** You left the game: auto blocks not sent yet aren't needed (removes still go). */
    void dropPendingAdds() {
        commands.removeIf(c -> {
            if (!c.startsWith("/block add ")) return false;
            String key = c.substring("/block add ".length()).toLowerCase(Locale.ROOT);
            autoAdding.remove(key);
            ours.remove(key);
            return true;
        });
    }

    /** One command of ours at a time, GAP apart. */
    private void command(String cmd, String name) {
        if (commands.contains(cmd)) return;
        commands.add(cmd);
        ours.put(name, Long.MAX_VALUE);   // until it's sent
        sendNext();
    }

    private void sendNext() {
        if (sending || commands.isEmpty()) return;
        sending = true;
        long wait = Math.max(0, nextCommandAt - System.currentTimeMillis());
        ctx.scheduler().later(Math.max(wait, 50), () -> {
            sending = false;
            String cmd = commands.poll();
            if (cmd == null) return;
            if (ctx.game().player() == null) {   // left the server: try again later
                commands.addFirst(cmd);
                nextCommandAt = System.currentTimeMillis() + GAP;
                sendNext();
                return;
            }
            String name = cmd.substring(cmd.lastIndexOf(' ') + 1).toLowerCase(Locale.ROOT);
            ours.put(name, System.currentTimeMillis() + HIDE);
            lastCommand = cmd;
            lastCommandAt = System.currentTimeMillis();
            nextCommandAt = lastCommandAt + GAP;
            ctx.game().sendChat(cmd);
            sendNext();
        });
    }

    /** True for a "Blocked X." / "Unblocked X." answering one of ours (not shown). */
    private boolean ours(String name) {
        Long until = ours.get(name.toLowerCase(Locale.ROOT));
        if (until == null) return false;
        ours.remove(name.toLowerCase(Locale.ROOT));
        return until >= System.currentTimeMillis();
    }

    /** A new connection: the next Hypixel server you land on gets a hidden list. */
    void connected() {
        joined = false;
        reading = null;
    }

    /** You moved to another Hypixel server. */
    void moved() {
        long now = System.currentTimeMillis();
        boolean due = !joined || (looking() && now - askedAt >= EVERY);
        joined = true;
        if (due) {
            askedAt = now;
            ctx.scheduler().later(JOIN_WAIT, this::ask);
        }
    }

    /** Whether any blocked nick on this account is still unnamed. */
    private boolean looking() {
        long now = System.currentTimeMillis();
        for (Entry e : list()) if (e.nick && now - e.since < KEEP_LOOKING) return true;
        return false;
    }

    private void ask() {
        if (ctx.game().player() == null || reading != null) return;
        if (sending || !commands.isEmpty()) {   // a block or unblock still to go would change the list mid-read
            ctx.scheduler().later(GAP, this::ask);
            return;
        }
        askedAt = System.currentTimeMillis();
        hideUntil = askedAt + HIDE;
        ctx.game().sendChat("/block list");
    }

    /** A chat line from the server. True to hide it (a line of our own hidden list). */
    boolean line(String message) {
        long now = System.currentTimeMillis();
        String[] lines = message.split("\n");
        boolean header = false, allOurs = true, ourReply = false;
        for (String raw : lines) {
            String l = raw.trim();
            Matcher m;
            if ((m = ADDED.matcher(l)).matches()) {
                boolean mine = ours(m.group(1));
                boolean auto = autoAdding.remove(m.group(1).toLowerCase(Locale.ROOT));
                added(m.group(1), now, auto);
                if (auto) listener.autoBlocked(m.group(1));
                if (mine) ourReply = true;
                else allOurs = false;
            } else if ((m = REMOVED.matcher(l)).matches()) {
                boolean mine = ours(m.group(1));
                if (!mine) leaveAlone.put(m.group(1).toLowerCase(Locale.ROOT), now + LEAVE_ALONE);   // you unblocked them yourself
                removed(m.group(1), now);
                if (mine && unblocking.remove(m.group(1).toLowerCase(Locale.ROOT))) listener.unblocked(m.group(1));
                if (mine) ourReply = true;
                else allOurs = false;
            } else if (COOLDOWN.matcher(l).find() && lastCommand != null && now - lastCommandAt < 3000 && lines.length == 1) {
                if (retried) {   // twice: it's dropped
                    retried = false;
                    autoAdding.remove(lastCommand.substring(lastCommand.lastIndexOf(' ') + 1).toLowerCase(Locale.ROOT));
                    return false;
                }
                retried = true;   // once more, a turn later
                commands.addFirst(lastCommand);
                ours.put(lastCommand.substring(lastCommand.lastIndexOf(' ') + 1).toLowerCase(Locale.ROOT), Long.MAX_VALUE);
                nextCommandAt = now + GAP;
                sendNext();
                return true;
            } else if ((m = HEADER.matcher(l)).find()) {
                header = true;
                page(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), now);
            } else if (EMPTY.matcher(l).find()) {
                if (now < hideUntil) {
                    hideUntil = now;
                    reconcile(new ArrayList<>(), true);   // nobody blocked
                    return true;
                }
                allOurs = false;
            } else if (reading != null && (m = ENTRY.matcher(l)).matches()) {
                reading.names.add(m.group(1));
                settleLater();
            } else if (!FILLER.matcher(l).find()) {
                allOurs = false;
            }
        }
        if (ourReply && allOurs && !header) return true;   // the reply to a /block of ours (dividers and all)
        boolean hide = now < hideUntil && (header || (allOurs && reading != null && reading.ours));
        if (hide) hideUntil = now + HIDE;
        return hide;
    }

    private void page(int page, int pages, long now) {
        if (reading == null || page == 1) reading = new Reading(now < hideUntil, page == 1, now);
        Reading r = reading;
        r.pages = pages;
        r.seen.add(page);
        if (r.ours && r.fromFirst) {   // walk the rest of the pages ourselves
            for (int p = 2; p <= pages; p++) {
                if (r.seen.contains(p) || r.asked.contains(p)) continue;
                int next = p;
                r.asked.add(next);
                ctx.scheduler().later(PAGE_GAP, () -> {
                    if (reading != r) return;
                    hideUntil = System.currentTimeMillis() + HIDE;
                    ctx.game().sendChat("/block list " + next);
                });
                break;
            }
        }
        settleLater();
    }

    /** Reconciles once the reply goes quiet: soon once every page is in, else after a while. */
    private void settleLater() {
        Reading r = reading;
        if (r.settle != null) r.settle.cancel();
        boolean all = r.fromFirst && r.seen.size() >= r.pages;
        r.settle = ctx.scheduler().later(all ? 500 : 3000, () -> {
            if (reading != r) return;
            reading = null;
            reconcile(r.names, r.whole());
        });
    }

    private void added(String name, long now, boolean auto) {
        changedAt = now;
        retried = false;
        List<Entry> list = list();
        for (Entry e : list) if (e.name.equalsIgnoreCase(name)) return;
        String key = name.toLowerCase(Locale.ROOT);
        Entry e = new Entry(name, auto || (nicks.contains(key) && !named.containsKey(key)), now);
        e.auto = auto;
        list.add(e);
        save();
        if (auto && named.containsKey(key)) unblockNamed(name, named.get(key));   // named while the block was on its way
    }

    private void removed(String name, long now) {
        changedAt = now;
        retried = false;
        if (list().removeIf(e -> e.name.equalsIgnoreCase(name))) save();
    }

    /** A list just read. Only a whole one (every page, nobody blocked meanwhile) can show changes. */
    void reconcile(List<String> names, boolean whole) {
        String account = account();
        if (account == null || !whole) return;
        long now = System.currentTimeMillis();
        List<Entry> list = list();
        Set<String> shown = new HashSet<>();
        for (String n : names) shown.add(n.toLowerCase(Locale.ROOT));
        Set<String> had = new HashSet<>();
        for (Entry e : list) had.add(e.name.toLowerCase(Locale.ROOT));
        List<Entry> gone = new ArrayList<>();
        for (Entry e : list) if (!shown.contains(e.name.toLowerCase(Locale.ROOT))) gone.add(e);
        List<String> fresh = new ArrayList<>();
        for (String n : names) if (!had.contains(n.toLowerCase(Locale.ROOT))) fresh.add(n);

        if (read.add(account)) {   // this account's first list: it starts from here, nothing to say
            list.removeAll(gone);
            for (String n : fresh) list.add(new Entry(n, nicks.contains(n.toLowerCase(Locale.ROOT)), now));
            save();
            return;
        }
        // renames: one gone and one new, or a pair a name found for that nick links
        Map<Entry, String> pairs = new LinkedHashMap<>();
        if (gone.size() == 1 && fresh.size() == 1) pairs.put(gone.get(0), fresh.get(0));
        else {
            for (Entry e : gone) {
                String real = named.get(e.name.toLowerCase(Locale.ROOT));
                if (real == null) continue;
                for (String n : fresh) if (n.equalsIgnoreCase(real) && !pairs.containsValue(n)) pairs.put(e, n);
            }
        }
        for (Map.Entry<Entry, String> p : pairs.entrySet()) {
            Entry e = p.getKey();
            String old = e.name;
            boolean wasNick = e.nick || e.auto;
            e.name = p.getValue();
            e.nick = false;
            gone.remove(e);
            fresh.remove(p.getValue());
            listener.renamed(old, e.name);
            if (auto && wasNick) command("/block remove " + e.name, e.name.toLowerCase(Locale.ROOT));   // named: the block isn't needed
        }
        if (!gone.isEmpty() && !fresh.isEmpty()) {
            List<String> old = new ArrayList<>();
            for (Entry e : gone) old.add(e.name);
            listener.several(old, new ArrayList<>(fresh));
        }
        list.removeAll(gone);   // unblocked some other way (Hypixel's menu)
        for (String n : fresh) list.add(new Entry(n, false, now));
        save();
    }

    /** This account's list (empty outside a world). */
    private List<Entry> list() {
        String account = account();
        return account == null ? new ArrayList<>() : lists.computeIfAbsent(account, k -> new ArrayList<>());
    }

    private String account() {
        LocalPlayer me = ctx.game().player();
        return me == null || me.uuid() == null ? null : me.uuid().toString().replace("-", "");
    }

    // ------------------------------------------------------------------ saving

    private void load() {
        try {
            if (!Files.exists(file)) return;
            Object root = Json.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            Map<String, Object> accounts = Json.obj(root, "accounts");
            if (accounts == null) return;
            for (Map.Entry<String, Object> a : accounts.entrySet()) {
                List<Entry> list = new ArrayList<>();
                Object entries = Json.at(a.getValue(), "list");
                if (entries instanceof List) for (Object o : (List<?>) entries) {
                    String name = Json.str(o, "name");
                    if (name == null) continue;
                    Entry e = new Entry(name, Boolean.TRUE.equals(Json.at(o, "nick")), Json.num(o, "since", 0).longValue());
                    e.auto = Boolean.TRUE.equals(Json.at(o, "auto"));
                    list.add(e);
                }
                lists.put(a.getKey(), list);
                if (Boolean.TRUE.equals(Json.at(a.getValue(), "read"))) read.add(a.getKey());
            }
        } catch (Exception e) {
            ctx.log().warn("Couldn't read the saved block list: " + e.getMessage());
        }
    }

    private void save() {
        Map<String, Object> accounts = new LinkedHashMap<>();
        for (Map.Entry<String, List<Entry>> a : lists.entrySet()) {
            List<Object> list = new ArrayList<>();
            for (Entry e : a.getValue()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", e.name);
                if (e.nick) m.put("nick", true);
                if (e.auto) m.put("auto", true);
                m.put("since", e.since);
                list.add(m);
            }
            Map<String, Object> acc = new LinkedHashMap<>();
            acc.put("read", read.contains(a.getKey()));
            acc.put("list", list);
            accounts.put(a.getKey(), acc);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("accounts", accounts);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("blocks.json.tmp");
            Files.write(tmp, Json.write(root).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            ctx.log().warn("Couldn't save the block list: " + e.getMessage());
        }
    }
}
