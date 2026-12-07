package prism.builtin.anticheat;

import java.util.ArrayDeque;

/**
 * The server's own lag, from the world time it sends every second (S03PacketTimeUpdate): ticks per
 * second over the last few seconds, and a server that stopped answering. While it lags, everyone's
 * movement comes slow, stuck or bunched, which looks like Timer, Stasis or a scaffold.
 */
final class ServerLag {
    /** Ticks a second under this: lagging (20 is normal). */
    static final double LOW_TPS = 16;
    /** After a stop, flags wait this long too. */
    private static final long AFTER_MS = 2000;

    private final ArrayDeque<long[]> samples = new ArrayDeque<>();   // {real ms, world age}
    private long lastAt, stopEndAt;

    /** A world time from the server, at {@code now}. */
    synchronized void time(long now, long worldAge) {
        if (lastAt != 0 && now - lastAt > 2000) stopEndAt = now;   // it had stopped answering: just back
        if (!samples.isEmpty() && worldAge < samples.peekLast()[1]) samples.clear();   // a new world
        samples.add(new long[] {now, worldAge});
        while (samples.size() > 2 && now - samples.peekFirst()[0] > 3500) samples.poll();
        lastAt = now;
    }

    /** A new world or server: start over. */
    synchronized void reset() {
        samples.clear();
        lastAt = stopEndAt = 0;
    }

    /** Ticks a second over the last 2-3.5 s, or -1 when not known yet. */
    synchronized double tps() {
        if (samples.size() < 2) return -1;
        long[] a = samples.peekFirst(), b = samples.peekLast();
        if (b[0] - a[0] < 1800) return -1;
        return Math.max(0, Math.min(20, (b[1] - a[1]) * 1000.0 / (b[0] - a[0])));
    }

    /** Whether the server lags now: slow ticks, stopped answering, or just back from a stop. */
    synchronized boolean lagging(long now) {
        if (lastAt == 0) return false;
        if (now - lastAt > 2000) return true;
        if (now - stopEndAt < AFTER_MS) return true;
        double tps = tps();
        return tps >= 0 && tps < LOW_TPS;
    }
}
