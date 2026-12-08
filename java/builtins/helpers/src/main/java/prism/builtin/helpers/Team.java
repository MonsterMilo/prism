package prism.builtin.helpers;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import prism.api.game.GameMode;
import prism.api.game.TabEntry;

/**
 * Your teammates: respawning (and for how long), out, or disconnected. Read from the server's lines
 * ("Name disconnected.", a death line that starts with their name, "... FINAL KILL!"), your bed's
 * state, and the tab list (a dead player is a spectator until they respawn).
 */
final class Team {
    static final long RESPAWN_MS = 5_000;

    enum State { RESPAWNING, OUT, DISCONNECTED }

    static final class Mate {
        final String name;
        State state;
        long until;

        Mate(String name) { this.name = name; }
    }

    /** Teammates by name, in tab order. */
    private final Map<String, Mate> mates = new LinkedHashMap<>();
    private String me, team;
    private boolean bed = true, running;

    void start() {
        running = true;
        bed = true;
        mates.clear();
    }

    void stop() {
        running = false;
        mates.clear();
    }

    void bedGone() { bed = false; }

    boolean running() { return running; }

    /** Who's on your team, from the tab list (once a second). */
    void tab(List<TabEntry> entries, String myName, long now) {
        if (!running) return;
        me = myName;
        team = null;
        for (TabEntry e : entries) if (e.name().equals(myName) && e.team() != null) team = e.team().name();
        if (team == null) return;
        Set<String> here = new LinkedHashSet<>();
        for (TabEntry e : entries) {
            if (e.team() == null || !team.equals(e.team().name()) || e.name().equals(myName)) continue;
            here.add(e.name());
            Mate m = mates.computeIfAbsent(e.name(), Mate::new);
            boolean watching = e.gameMode() == GameMode.SPECTATOR;
            if (watching && m.state == null) died(m, now);
            else if (!watching && m.state == State.RESPAWNING && now >= m.until) m.state = null;
        }
        // a mate who quit or was final-killed leaves tab: keep them for their "DC" / "out" line
        mates.entrySet().removeIf(en -> !here.contains(en.getKey())
                && en.getValue().state != State.DISCONNECTED && en.getValue().state != State.OUT);
    }

    private void died(Mate m, long now) {
        m.state = bed ? State.RESPAWNING : State.OUT;
        m.until = now + RESPAWN_MS;
    }

    /**
     * A server line. Returns the teammate it was about and what happened ("final", "bed", "kill"),
     * or null.
     */
    String[] chat(String line, long now) {
        if (!running || mates.isEmpty()) return null;
        if (line.endsWith(" disconnected.")) {
            Mate m = mates.get(line.substring(0, line.length() - " disconnected.".length()));
            if (m != null) m.state = State.DISCONNECTED;
            return null;
        }
        if (line.endsWith(" reconnected.")) {
            Mate m = mates.get(line.substring(0, line.length() - " reconnected.".length()));
            if (m != null && m.state == State.DISCONNECTED) m.state = null;
            return null;
        }
        if (line.contains(":") || line.contains(" purchased ")) return null;   // chat, shop lines
        boolean fin = line.endsWith("FINAL KILL!");
        if (line.startsWith("BED DESTRUCTION > ")) {
            for (Mate m : mates.values()) if (mentions(line, m.name)) return new String[] {m.name, "bed"};
            return null;
        }
        int space = line.indexOf(' ');
        String first = space < 0 ? line : line.substring(0, space);
        Mate victim = mates.get(first);
        if (victim != null) {
            if (fin) victim.state = State.OUT;
            else if (victim.state != State.OUT) died(victim, now);
            return null;
        }
        if (first.equals(me)) return null;   // your own death; a teammate may have killed nobody
        for (Mate m : mates.values()) if (mentions(line, m.name)) return new String[] {m.name, fin ? "final" : "kill"};
        return null;
    }

    private static boolean mentions(String line, String name) {
        int at = line.indexOf(name);
        while (at >= 0) {
            boolean start = at == 0 || !word(line.charAt(at - 1));
            int end = at + name.length();
            if (start && (end >= line.length() || !word(line.charAt(end)))) return true;
            at = line.indexOf(name, at + 1);
        }
        return false;
    }

    private static boolean word(char c) { return Character.isLetterOrDigit(c) || c == '_'; }

    /** "Bob 4s · Ann out · Cid DC", or null when everyone's fine. */
    String line(long now) {
        StringBuilder out = new StringBuilder();
        for (Mate m : mates.values()) {
            if (m.state == null) continue;
            String part;
            if (m.state == State.RESPAWNING) {
                long left = (m.until - now + 999) / 1000;
                if (left <= 0) continue;
                part = "§f" + m.name + " §e" + left + "s";
            } else if (m.state == State.OUT) {
                part = "§8" + m.name + " §cout";
            } else {
                part = "§7" + m.name + " §8DC";
            }
            if (out.length() > 0) out.append(" §8· ");
            out.append(part);
        }
        return out.length() == 0 ? null : out.toString();
    }
}
