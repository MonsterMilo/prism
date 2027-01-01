package prism.builtin.lobby;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Cheat-tagged players who just left a Bed Wars lobby (Prism's server says who, with their Urchin tag).
 * Nobody here is checked routinely: one status check each, and only while you're in a pregame.
 */
final class Cheaters {
    /** At most this many wait; the oldest go first. */
    private static final int MAX = 30;

    private final Map<UUID, Finder.Entry> left = new LinkedHashMap<>();

    /** Left a lobby at {@code at}: due a check {@link Finder#LEFT_WAIT} later. */
    void left(UUID id, String name, String tag, long at) {
        Finder.Entry e = new Finder.Entry(id, name == null ? "Someone" : name);
        e.why = Finder.URCHIN + tag;
        e.cheat = tag;
        e.added = at;
        e.retryAt = at + Finder.LEFT_WAIT;
        left.remove(id);
        left.put(id, e);
        if (left.size() > MAX) left.remove(left.keySet().iterator().next());
    }

    /** Back in a lobby: not in a game. */
    void back(UUID id) { left.remove(id); }

    /** Their check failed: due again {@code wait} later, unless they left another lobby meanwhile. */
    void failed(Finder.Entry e, long now, long wait) {
        e.retryAt = now + wait;
        left.putIfAbsent(e.id, e);
    }

    /** Takes the next one to check, the latest to leave first, or null. Too old to be in your pregame: dropped. */
    Finder.Entry next(long now) {
        Finder.Entry best = null;
        for (Iterator<Finder.Entry> it = left.values().iterator(); it.hasNext(); ) {
            Finder.Entry e = it.next();
            if (now - e.added > Finder.BEFORE_YOU) it.remove();
            else if (e.retryAt <= now && (best == null || e.added >= best.added)) best = e;
        }
        if (best != null) left.remove(best.id);
        return best;
    }
}
