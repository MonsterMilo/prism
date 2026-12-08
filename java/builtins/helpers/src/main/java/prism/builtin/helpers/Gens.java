package prism.builtin.helpers;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.game.Entity;

/**
 * When the next diamond and emerald spawn, and each generator's tier. Counted from the game's start
 * line and the upgrade lines, and put right whenever a generator's hologram ("Spawns in 12 seconds")
 * is in view. Measured in recorded games: the first diamond 31 s after the start line, then every
 * 30 s (Tier I), 22.5 s (II), 12 s (III); emeralds every 65/50 s in Solo and Doubles, 55/40 s in
 * 3v3v3v3 and 4v4v4v4. Emerald III was never recorded, so its time is taken from the holograms.
 */
final class Gens {
    static final int DIAMOND = 0, EMERALD = 1;
    private static final long FIRST_MS = 31_000;
    private static final double[][] SMALL = {{0, 30, 22.5, 12}, {0, 65, 50, 35}}, BIG = {{0, 30, 22.5, 12}, {0, 55, 40, 27}};
    private static final boolean[][] MEASURED = {{false, true, true, true}, {false, true, true, false}};
    static final Pattern UPGRADE = Pattern.compile("^(Diamond|Emerald) Generators have been upgraded to Tier (I{1,3}|IV)$");
    private static final Pattern SPAWNS = Pattern.compile("^Spawns in (\\d+) seconds?$");
    private static final Pattern TIER = Pattern.compile("^Tier (I{1,3}|IV)$");

    /** Each kind's tier, next spawn (ms) and whether a hologram put it right yet. */
    private final int[] tier = new int[2];
    private final long[] next = new long[2];
    private final boolean[] synced = new boolean[2], known = new boolean[2];
    /** The longest count a hologram showed, per kind and tier: that tier's time once seen. */
    private final int[][] learned = new int[2][5];
    private boolean big, running;

    void start(long now, boolean bigTeams) {
        big = bigTeams;
        running = true;
        forget();
        tier[DIAMOND] = tier[EMERALD] = 1;
        synced[DIAMOND] = synced[EMERALD] = false;
        known[DIAMOND] = known[EMERALD] = true;
        next[DIAMOND] = now + FIRST_MS;
        next[EMERALD] = now + FIRST_MS + (long) (period(EMERALD, 1) * 1000);
    }

    /** Joined a game already running: each kind is known once its hologram is seen. */
    void resume(boolean bigTeams) {
        if (running) return;
        big = bigTeams;
        running = true;
        forget();
        tier[DIAMOND] = tier[EMERALD] = 1;
        synced[DIAMOND] = synced[EMERALD] = known[DIAMOND] = known[EMERALD] = false;
    }

    void stop() { running = false; }

    /** Learned times are per game: other modes have other gens. */
    private void forget() {
        for (int[] a : learned) java.util.Arrays.fill(a, 0);
    }

    boolean running() { return running; }

    /** A chat line: an upgrade starts the next spawn one new period later. */
    void chat(String line, long now) {
        Matcher m = UPGRADE.matcher(line);
        if (!m.matches() || !running) return;
        int k = m.group(1).equals("Diamond") ? DIAMOND : EMERALD;
        tier[k] = roman(m.group(2));
        next[k] = now + (long) (period(k, tier[k]) * 1000);
    }

    /** The holograms in view: the stack of lines over each generator ("Tier II", "Diamond", "Spawns in 9 seconds"). */
    void holograms(List<Entity> entities, long now) {
        Map<Long, String[]> stacks = new HashMap<>();   // x,z -> {tier, kind, spawns}
        for (Entity e : entities) {
            if (!"ArmorStand".equals(e.type())) continue;
            String name = plain(e.customName());
            if (name.isEmpty()) continue;
            long key = Math.round(e.x() * 2) * 100_000L + Math.round(e.z() * 2);
            String[] s = stacks.computeIfAbsent(key, x -> new String[3]);
            if (TIER.matcher(name).matches()) s[0] = name;
            else if (name.equals("Diamond") || name.equals("Emerald")) s[1] = name;
            else if (SPAWNS.matcher(name).matches()) s[2] = name;
        }
        for (String[] s : stacks.values()) {
            if (s[1] == null || s[2] == null) continue;
            Matcher sp = SPAWNS.matcher(s[2]);
            if (!sp.matches()) continue;
            int k = s[1].equals("Diamond") ? DIAMOND : EMERALD, seconds = Integer.parseInt(sp.group(1));
            if (s[0] != null) {
                Matcher t = TIER.matcher(s[0]);
                if (t.matches()) {
                    int shown = roman(t.group(1));
                    if (shown > tier[k]) tier[k] = shown;   // missed the upgrade line
                    if (shown == tier[k] && seconds > learned[k][shown]) learned[k][shown] = seconds;
                }
            }
            // the hologram shows whole seconds left, rounded up: keep our time unless it's clearly off
            long said = now + seconds * 1000L;
            if (!synced[k] || Math.abs(next[k] - said) > 1200) next[k] = said;
            synced[k] = known[k] = true;
        }
    }

    int tier(int kind) { return tier[kind]; }

    /** Whole seconds to the next spawn (rolled on past spawns nobody saw); -1 while not known. */
    int left(int kind, long now) {
        if (!known[kind]) return -1;
        double p = period(kind, tier[kind]) * 1000;
        if (next[kind] <= now) next[kind] += (long) (Math.ceil((now - next[kind] + 1) / p) * p);
        return (int) Math.max(0, (next[kind] - now + 999) / 1000);
    }

    private double period(int kind, int t) {
        int i = Math.max(1, Math.min(3, t));
        if (!MEASURED[kind][i] && learned[kind][i] > 0) return learned[kind][i];
        return (big ? BIG : SMALL)[kind][i];
    }

    static int roman(String r) {
        switch (r) {
            case "I": return 1;
            case "II": return 2;
            case "III": return 3;
            default: return 4;
        }
    }

    static String roman(int n) { return n <= 1 ? "I" : n == 2 ? "II" : n == 3 ? "III" : "IV"; }

    static String plain(String s) { return s == null ? "" : s.replaceAll("§.", "").trim(); }
}
