package prism.builtin.lobby;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The sniper list and what's known about where each one is: who to check next, who might be in
 * your pregame. No game or web calls here (the plugin does those), so it can be tested on its own.
 */
final class Finder {
    /** Where a sniper is, as of their last status check. */
    enum State { NEW, BEDWARS, ONLINE, OFFLINE, HIDDEN }

    static final class Entry {
        final UUID id;
        String name, why;
        long added, checked, onlineAt, inGameAt, whereSince, retryAt;
        State state = State.NEW;
        String mode, map;
        /** Added with /sniper add: stays when Urchin takes a tag back. */
        boolean manual;
        /** Added with /sniper add since the game started: checked before everyone else whenever due (not saved). */
        boolean priority;
        /** On Prism's shared list of Aurora snipers. */
        boolean aurora;
        /** Not a listed sniper but a cheater who left a lobby ({@link Cheaters}): their tag, else null. */
        String cheat;
        /** Last seen in a Bed Wars lobby and not seen leaving since, 0 when they left (not saved). */
        long lobbyAt;
        /** Offline checks in a row: the more, the less often they're checked. */
        int misses;
        /** Times seen online at each hour of the day (local time), one per sitting. */
        final int[] hours = new int[24];
        /** Bed Wars modes they were seen in, with how often. */
        final Map<String, Integer> modes = new LinkedHashMap<>();

        Entry(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    /** How often each kind of sniper is checked. Offline ones go oldest first, with what's left of the budget. */
    static final long BEDWARS_EVERY = 60_000, ONLINE_EVERY = 5 * 60_000, OFFLINE_EVERY = 20 * 60_000;
    /**
     * Offline ones slow down the more checks in a row find them offline: every {@link #OFFLINE_EVERY} for
     * the first {@link #SLOW_AFTER}, then {@link #SLOW_EVERY}, then {@link #RARE_EVERY} after {@link #RARE_AFTER}.
     * Seen online in the last {@link #DAY}: every {@link #ACTIVE_EVERY} whatever the misses. At an hour
     * they usually play, twice as often.
     */
    static final long ACTIVE_EVERY = 10 * 60_000, SLOW_EVERY = 60 * 60_000, RARE_EVERY = 3 * 60 * 60_000, DAY = 24 * 60 * 60_000L;
    static final int SLOW_AFTER = 6, RARE_AFTER = 20;
    /** Online again after this long counts as a new sitting (for the hours they play). */
    static final long SITTING = 30 * 60_000;
    /** Snipers who usually play at this hour (and your mode) are checked in pregame if not checked this recently. */
    static final long HABIT_FRESH = 10 * 60_000;
    /** The time zone hours are counted in. */
    static java.time.ZoneId zone = java.time.ZoneId.systemDefault();
    /** Offline at a check this soon after being seen in your game: they hide their status. */
    static final long HIDDEN_WINDOW = 3 * 60_000;
    /** Snipers seen in Bed Wars this recently are checked when you join a pregame. */
    static final long RECENT = 15 * 60_000;
    /** On your map since this long before your pregame: a game that was already running, not yours. */
    static final long BEFORE_YOU = 4 * 60_000;
    /** Offline (or never seen online) this long: off the list. */
    static final long FORGET = 30L * 24 * 60 * 60_000;
    /** Checked at most this many at once when you join a pregame. */
    static final int PREGAME_MAX = 20;

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    /** Your party members at the start of each game, with when (only the last {@link #MATE_DAYS}). */
    private final Map<UUID, List<Long>> mates = new LinkedHashMap<>();
    /** Partied with this many games in {@link #MATE_DAYS}: a regular, never warned about. */
    static final int MATE_GAMES = 3;
    static final long MATE_DAYS = 14L * 24 * 60 * 60_000;

    /** A game started with these players in your party. */
    void partyGame(Collection<UUID> party, long now) {
        for (UUID id : party) mates.computeIfAbsent(id, k -> new ArrayList<>()).add(now);
        forgetMates(now);
    }

    /** Someone you've played {@link #MATE_GAMES} games with in your party lately. */
    boolean regular(UUID id, long now) {
        List<Long> games = mates.get(id);
        if (games == null) return false;
        int n = 0;
        for (long at : games) if (now - at < MATE_DAYS) n++;
        return n >= MATE_GAMES;
    }

    private void forgetMates(long now) {
        for (java.util.Iterator<List<Long>> it = mates.values().iterator(); it.hasNext(); ) {
            List<Long> games = it.next();
            games.removeIf(at -> now - at >= MATE_DAYS);
            if (games.isEmpty()) it.remove();
        }
    }

    Map<String, Object> saveMates() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<UUID, List<Long>> e : mates.entrySet()) out.put(e.getKey().toString(), new ArrayList<Object>(e.getValue()));
        return out;
    }

    void loadMates(Object saved, long now) {
        if (!(saved instanceof Map)) return;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) saved).entrySet()) {
            if (!(e.getValue() instanceof List)) continue;
            try {
                List<Long> games = new ArrayList<>();
                for (Object at : (List<?>) e.getValue()) if (at instanceof Number) games.add(((Number) at).longValue());
                mates.put(UUID.fromString(String.valueOf(e.getKey())), games);
            } catch (IllegalArgumentException bad) {
                // a broken row: skipped
            }
        }
        forgetMates(now);
    }

    Collection<Entry> all() { return entries.values(); }

    int size() { return entries.size(); }

    Entry get(UUID id) { return entries.get(id); }

    Entry byName(String name) {
        for (Entry e : entries.values()) if (e.name != null && e.name.equalsIgnoreCase(name)) return e;
        return null;
    }

    /**
     * Adds a sniper, or refreshes one already listed. {@code inGame}: seen in your game just now,
     * so a status check that says offline means they hide it. Returns true when they're new.
     */
    boolean add(UUID id, String name, String why, long now, boolean inGame) {
        Entry e = entries.get(id);
        boolean fresh = e == null;
        if (fresh) {
            e = new Entry(id, name);
            e.added = now;
            entries.put(id, e);
        }
        if (name != null) e.name = name;
        if (why != null) e.why = why;
        if (inGame) {
            e.inGameAt = now;
            seenOnline(e, now);
            if (e.state == State.HIDDEN || e.state == State.OFFLINE) {
                e.state = State.NEW;   // seen again: check once more
                e.checked = 0;
            }
        }
        return fresh;
    }

    /**
     * Met in your game with these sniper tags. A {@link #shared} list's sniper keeps its reason, which
     * says who put them here: that list can still take them off, and /sniper clear leaves them.
     */
    boolean met(UUID id, String name, String tags, long now) {
        Entry e = entries.get(id);
        boolean listed = e != null && e.why != null && (e.why.startsWith(URCHIN) || e.why.startsWith(AURORA));
        return add(id, name, listed ? null : tags, now, true);
    }

    Entry remove(UUID id) { return entries.remove(id); }

    /** Why a player is on the list when the shared Urchin list put them there. */
    static final String URCHIN = "Urchin: ";

    /**
     * A change from the shared list of Urchin sniper tags: {@code active} puts them on the list, and
     * not active (Urchin took the tag back) takes them off unless you added them yourself. A removal
     * for someone who isn't listed does nothing. Returns true when the list changed.
     */
    boolean urchin(UUID id, String name, List<String> tags, boolean active, long now) {
        Entry e = entries.get(id);
        if (!active) {
            if (e == null || e.manual) return false;
            if (e.aurora) e.why = AURORA + "Sniper";   // Aurora still says so
            else entries.remove(id);
            return true;
        }
        String why = URCHIN + (tags == null || tags.isEmpty() ? "Sniper" : String.join(", ", tags));
        if (e != null) {
            if (name != null) e.name = name;
            boolean named = e.why == null || e.why.startsWith(AURORA);   // so Aurora taking its tag back leaves them on
            if (named) e.why = why;
            return named || name != null;
        }
        add(id, name, why, now, false);
        return true;
    }

    /** Why a player is on the list when Aurora tagged them. */
    static final String AURORA = "Aurora: ";

    /**
     * A change from the shared list of Aurora snipers, like {@link #urchin}: no longer active takes off
     * only players that list put here. Returns true when something changed.
     */
    boolean aurora(UUID id, String name, List<String> tags, boolean active, long now) {
        Entry e = entries.get(id);
        if (!active) {
            if (e == null || !e.aurora) return false;
            e.aurora = false;
            if (!e.manual && e.why != null && e.why.startsWith(AURORA)) entries.remove(id);
            return true;
        }
        add(id, name, e == null || e.why == null ? AURORA + (tags == null || tags.isEmpty() ? "Sniper" : String.join(", ", tags)) : null, now, false);
        entries.get(id).aurora = true;
        return true;
    }

    /** From a shared list (Urchin's or Aurora's) and not added by you: /sniper clear leaves them. */
    static boolean shared(Entry e) { return !e.manual && (e.aurora || e.why != null && e.why.startsWith(URCHIN)); }

    void clear() { entries.clear(); }

    /** Takes off everyone but the {@link #shared} snipers; returns how many went. */
    int clearOwn() {
        int n = 0;
        for (java.util.Iterator<Entry> it = entries.values().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (shared(e)) continue;
            it.remove();
            n++;
        }
        return n;
    }

    /** When this sniper is next due for a status check (Long.MAX_VALUE: never). */
    static long due(Entry e, long now) {
        long base;
        switch (e.state) {
            case NEW: base = 0; break;
            case BEDWARS: base = e.checked + BEDWARS_EVERY; break;
            case ONLINE: base = e.checked + ONLINE_EVERY; break;
            case OFFLINE: base = e.checked + offlineEvery(e, now); break;
            default: return Long.MAX_VALUE;
        }
        return Math.max(base, e.retryAt);
    }

    /** How long an offline sniper waits between checks. */
    static long offlineEvery(Entry e, long now) {
        long every = e.onlineAt > 0 && now - e.onlineAt < DAY ? ACTIVE_EVERY
                : e.misses < SLOW_AFTER ? OFFLINE_EVERY : e.misses < RARE_AFTER ? SLOW_EVERY : RARE_EVERY;
        return usualHour(e, now) ? every / 2 : every;
    }

    /** The hour of the day (0-23) in {@link #zone}. */
    static int hour(long now) { return java.time.Instant.ofEpochMilli(now).atZone(zone).getHour(); }

    /** They were seen online at least twice at this hour or the next. */
    static boolean usualHour(Entry e, long now) {
        int h = hour(now);
        return e.hours[h] + e.hours[(h + 1) % 24] >= 2;
    }

    /** They played this mode before, or nothing's known about their modes. */
    static boolean usualMode(Entry e, String mode) {
        return e.modes.isEmpty() || mode != null && e.modes.containsKey(mode.toUpperCase(Locale.ROOT));
    }

    /** Online at {@code now}: a new sitting counts toward the hours they play. */
    private static void seenOnline(Entry e, long now) {
        if (e.onlineAt == 0 || now - e.onlineAt >= SITTING) e.hours[hour(now)]++;
        e.onlineAt = now;
        e.misses = 0;
    }

    /**
     * Seen in your Bed Wars lobby's tab list: online in Bed Wars right now, even if they hide their status.
     * Returns true when that's news (they weren't known to be in a Bed Wars lobby).
     */
    boolean sighted(Entry e, String name, long now) {
        boolean news = e.state != State.BEDWARS || !"LOBBY".equals(e.mode);
        if (name != null) e.name = name;
        seenOnline(e, now);
        e.checked = now;
        e.retryAt = 0;
        e.lobbyAt = now;
        if (news) {
            e.state = State.BEDWARS;
            e.mode = "LOBBY";
            e.map = null;
            e.whereSince = now;
        }
        return news;
    }

    /** After a lobby leave: a status check this much later shows the game they queued into. */
    static final long LEFT_WAIT = 2_000;
    /** Seen in a lobby this recently, "offline" only means they hide it (the feed repeats who's still there every 45 s or so). */
    static final long IN_LOBBY = 2 * 60_000;

    /**
     * Seen joining, in, or leaving a Bed Wars lobby at {@code at}, by the lobby feed. One who left may be
     * queueing: they're due a check {@link #LEFT_WAIT} later. Some leaves are false, so it's only a hint. Returns
     * false when something newer is known about them already.
     */
    boolean inLobby(Entry e, String name, boolean left, long at) {
        if (at <= e.checked) return false;
        sighted(e, name, at);
        if (left) {
            e.retryAt = at + LEFT_WAIT;
            e.lobbyAt = 0;
        }
        return true;
    }

    /**
     * The sniper to check next, or null when nobody is due: urgent ones, then the ones you added this
     * session, then new ones, Bed Wars, online, offline (oldest first).
     */
    Entry next(long now, Collection<UUID> urgent) {
        for (UUID id : urgent) {
            Entry e = entries.get(id);
            if (e != null && e.state != State.HIDDEN && e.retryAt <= now) return e;
        }
        Entry best = null;
        int bestRank = Integer.MAX_VALUE;
        int states = State.values().length;
        for (Entry e : entries.values()) {
            long due = due(e, now);
            if (due > now) continue;
            int rank = e.state.ordinal() + (e.priority ? 0 : states);
            if (rank < bestRank || rank == bestRank && e.checked < best.checked) {
                best = e;
                bestRank = rank;
            }
        }
        return best;
    }

    /** A status answer: online, and if so the game type, mode and map (null when unknown). */
    void status(Entry e, boolean online, String gameType, String mode, String map, long now) {
        e.checked = now;
        e.retryAt = 0;
        if (!online && e.lobbyAt > 0 && now - e.lobbyAt < IN_LOBBY) return;   // seen in a lobby just now: they hide their status
        e.lobbyAt = 0;
        if (!online) {
            boolean justSeen = e.inGameAt > 0 && now - e.inGameAt < HIDDEN_WINDOW;
            e.state = justSeen ? State.HIDDEN : State.OFFLINE;
            e.mode = e.map = null;
            e.misses++;
            return;
        }
        seenOnline(e, now);
        if ("BEDWARS".equalsIgnoreCase(gameType) && mode != null && !"LOBBY".equalsIgnoreCase(mode) && !mode.equals(e.mode)) {
            e.modes.merge(mode.toUpperCase(Locale.ROOT), 1, Integer::sum);   // once per game they're seen in
        }
        State was = e.state;
        String oldMode = e.mode, oldMap = e.map;
        e.state = "BEDWARS".equalsIgnoreCase(gameType) ? State.BEDWARS : State.ONLINE;
        e.mode = mode;
        e.map = map;
        boolean moved = was != e.state || !same(oldMode, mode) || !same(oldMap, map);
        if (moved || e.whereSince == 0) e.whereSince = now;
    }

    /** A failed check: tried again a little later. */
    void failed(Entry e, long now, long wait) { e.retryAt = now + wait; }

    /**
     * Snipers to check while you're in a {@code mode} pregame: online recently (in Bed Wars or anywhere
     * else, since someone in the main lobby can queue in a few seconds later), Bed Wars first, then most
     * recently seen; then offline ones who usually play now (and your mode), if not checked lately.
     */
    List<Entry> candidates(long now, String mode) {
        List<Entry> out = new ArrayList<>(), habit = new ArrayList<>();
        for (Entry e : entries.values()) {
            if ((e.state == State.BEDWARS || e.state == State.ONLINE) && now - e.onlineAt < RECENT) out.add(e);
            else if (e.state == State.OFFLINE && now - e.checked >= HABIT_FRESH && usualHour(e, now) && usualMode(e, mode)) habit.add(e);
        }
        out.sort(Comparator.comparingInt((Entry e) -> e.state == State.BEDWARS ? 0 : 1)
                .thenComparing(Comparator.comparingLong((Entry e) -> e.onlineAt).reversed()));
        habit.sort(Comparator.comparingLong((Entry e) -> e.onlineAt).reversed());
        out.addAll(habit);
        return out.size() > PREGAME_MAX ? new ArrayList<>(out.subList(0, PREGAME_MAX)) : out;
    }

    /** Whether a sniper may be in the pregame you joined at {@code since} (same mode and map, and not there long before you). */
    static boolean inYourGame(Entry e, String mode, String map, long since) {
        if (e.state != State.BEDWARS || e.mode == null || e.map == null || mode == null || map == null) return false;
        if (!e.mode.equalsIgnoreCase(mode) || !e.map.equalsIgnoreCase(map)) return false;
        return e.whereSince >= since - BEFORE_YOU;
    }

    /** Takes off snipers not seen online for {@link #FORGET}; returns how many went. */
    int prune(long now) {
        int n = 0;
        for (java.util.Iterator<Entry> it = entries.values().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            long last = Math.max(e.onlineAt, e.added);
            if (now - last > FORGET) {
                it.remove();
                n++;
            }
        }
        return n;
    }

    /** A blacklist's tag type as Blacklist Tags names it: "possible_sniper" or "POSSIBLE SNIPER" as "Possible Sniper". */
    static String tagName(String type) {
        StringBuilder out = new StringBuilder();
        for (String w : type.trim().replace('_', ' ').replace('-', ' ').toLowerCase(Locale.ROOT).split(" +")) {
            if (w.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return out.toString();
    }

    private static boolean same(String a, String b) { return a == null ? b == null : a.equalsIgnoreCase(b); }

    /** "BEDWARS_EIGHT_TWO" as "Doubles". */
    static String mode(String mode) {
        if (mode == null) return "?";
        String m = mode.toUpperCase(Locale.ROOT).replace("BEDWARS_", "");
        switch (m) {
            case "EIGHT_ONE": return "Solo";
            case "EIGHT_TWO": return "Doubles";
            case "FOUR_THREE": return "Threes";
            case "FOUR_FOUR": return "Fours";
            case "TWO_FOUR": return "4v4";
            case "LOBBY": return "Lobby";
            default:
                String s = m.replace('_', ' ').toLowerCase(Locale.ROOT);
                return s.isEmpty() ? "?" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
        }
    }

    // ------------------------------------------------------------------ saving

    List<Map<String, Object>> save() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("uuid", e.id.toString());
            m.put("name", e.name);
            if (e.why != null) m.put("why", e.why);
            m.put("added", e.added);
            m.put("checked", e.checked);
            m.put("online", e.onlineAt);
            m.put("state", e.state.name());
            if (e.mode != null) m.put("mode", e.mode);
            if (e.map != null) m.put("map", e.map);
            m.put("since", e.whereSince);
            if (e.manual) m.put("manual", true);
            if (e.aurora) m.put("aurora", true);
            if (e.misses > 0) m.put("misses", e.misses);
            List<Object> hours = new ArrayList<>();
            boolean any = false;
            for (int h : e.hours) {
                hours.add(h);
                any |= h > 0;
            }
            if (any) m.put("hours", hours);
            if (!e.modes.isEmpty()) m.put("modes", new LinkedHashMap<String, Object>(e.modes));
            out.add(m);
        }
        return out;
    }

    void load(Object list) {
        if (!(list instanceof List)) return;
        for (Object o : (List<?>) list) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            try {
                Entry e = new Entry(UUID.fromString(String.valueOf(m.get("uuid"))), str(m.get("name")));
                e.why = str(m.get("why"));
                e.added = num(m.get("added"));
                e.checked = num(m.get("checked"));
                e.onlineAt = num(m.get("online"));
                e.state = State.valueOf(String.valueOf(m.get("state")));
                e.mode = str(m.get("mode"));
                e.map = str(m.get("map"));
                e.whereSince = num(m.get("since"));
                e.manual = Boolean.TRUE.equals(m.get("manual"));
                e.aurora = Boolean.TRUE.equals(m.get("aurora"));
                e.misses = (int) num(m.get("misses"));
                // saved before misses were counted: offline for over a day of checks means slowed down already
                if (!m.containsKey("misses") && e.state == State.OFFLINE && e.onlineAt == 0 && e.checked - e.added > DAY) e.misses = SLOW_AFTER;
                Object hours = m.get("hours");
                if (hours instanceof List && ((List<?>) hours).size() == 24) {
                    for (int h = 0; h < 24; h++) e.hours[h] = (int) num(((List<?>) hours).get(h));
                }
                Object modes = m.get("modes");
                if (modes instanceof Map) {
                    for (Map.Entry<?, ?> me : ((Map<?, ?>) modes).entrySet()) e.modes.put(String.valueOf(me.getKey()), (int) num(me.getValue()));
                }
                entries.put(e.id, e);
            } catch (RuntimeException bad) {
                // a broken row: skipped
            }
        }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static long num(Object o) { return o instanceof Number ? ((Number) o).longValue() : 0; }
}
