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

        Entry(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    /** How often each kind of sniper is checked. Offline ones go oldest first, with what's left of the budget. */
    static final long BEDWARS_EVERY = 60_000, ONLINE_EVERY = 5 * 60_000, OFFLINE_EVERY = 20 * 60_000;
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
            e.onlineAt = now;
            if (e.state == State.HIDDEN || e.state == State.OFFLINE) {
                e.state = State.NEW;   // seen again: check once more
                e.checked = 0;
            }
        }
        return fresh;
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
            entries.remove(id);
            return true;
        }
        String why = URCHIN + (tags == null || tags.isEmpty() ? "Sniper" : String.join(", ", tags));
        if (e != null) {
            if (name != null) e.name = name;
            if (e.why == null) e.why = why;
            return name != null;
        }
        add(id, name, why, now, false);
        return true;
    }

    void clear() { entries.clear(); }

    /** Takes off everyone but the shared Urchin list's snipers (those come from Urchin, not you); returns how many went. */
    int clearOwn() {
        int n = 0;
        for (java.util.Iterator<Entry> it = entries.values().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (e.why != null && e.why.startsWith(URCHIN) && !e.manual) continue;
            it.remove();
            n++;
        }
        return n;
    }

    /** When this sniper is next due for a status check (Long.MAX_VALUE: never). */
    static long due(Entry e) {
        long base;
        switch (e.state) {
            case NEW: base = 0; break;
            case BEDWARS: base = e.checked + BEDWARS_EVERY; break;
            case ONLINE: base = e.checked + ONLINE_EVERY; break;
            case OFFLINE: base = e.checked + OFFLINE_EVERY; break;
            default: return Long.MAX_VALUE;
        }
        return Math.max(base, e.retryAt);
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
            long due = due(e);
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
        if (!online) {
            boolean justSeen = e.inGameAt > 0 && now - e.inGameAt < HIDDEN_WINDOW;
            e.state = justSeen ? State.HIDDEN : State.OFFLINE;
            e.mode = e.map = null;
            return;
        }
        e.onlineAt = now;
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
     * Snipers to check while you're in a pregame: online recently (in Bed Wars or anywhere else, since
     * someone in the main lobby can queue in a few seconds later), Bed Wars first, then most recently seen.
     */
    List<Entry> candidates(long now) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            if ((e.state == State.BEDWARS || e.state == State.ONLINE) && now - e.onlineAt < RECENT) out.add(e);
        }
        out.sort(Comparator.comparingInt((Entry e) -> e.state == State.BEDWARS ? 0 : 1)
                .thenComparing(Comparator.comparingLong((Entry e) -> e.onlineAt).reversed()));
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
                entries.put(e.id, e);
            } catch (RuntimeException bad) {
                // a broken row: skipped
            }
        }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static long num(Object o) { return o instanceof Number ? ((Number) o).longValue() : 0; }
}
