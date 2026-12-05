package prism.builtin.anticheat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hypixel /replay: its bar says "Playing 00:31 / 30:33 1.0x" (or Paused). The checks run on the
 * replay's own clock there: at 0.25x the packets come four times slower, at 2x twice as fast, and
 * jumping along the timeline (or back) starts everyone's timing fresh instead of looking like a
 * freeze.
 */
final class ReplayClock {
    static final Pattern BAR = Pattern.compile("(Playing|Paused)\\s+((?:\\d+:)?\\d+:\\d\\d)\\s*/.*?([\\d.]+)x");

    double t, real, speed = 1;
    boolean paused;
    Double at;
    /** The last bar paused, played or changed the speed. */
    boolean changed;

    /** Playing at 1.0x: the only time flags are said (at other speeds packets come bunched or spread out). */
    boolean normal() { return !paused && Math.abs(speed - 1) < 0.01; }

    /** A jump along the timeline: the gap to leave, and whether it went back. */
    static final class Jump {
        final double from, to;
        final boolean back;
        Jump(double from, double to, boolean back) { this.from = from; this.to = to; this.back = back; }
    }

    ReplayClock(double now) { t = now; real = now; }

    /** Engine time for a packet arriving now. */
    double now(double real) {
        double dt = Math.max(0, real - this.real);
        this.real = real;
        if (!paused) {
            t += dt * speed;
            if (at != null) at += dt * speed;
        }
        return t;
    }

    /** The bar's text: the jump to mark when they jumped along the timeline, else null. */
    Jump bar(String text, double real) {
        Matcher m = BAR.matcher(text);
        if (!m.find()) return null;
        now(real);
        boolean wasPaused = paused;
        double wasSpeed = speed;
        paused = m.group(1).equals("Paused");
        double sp;
        try { sp = Double.parseDouble(m.group(3)); } catch (NumberFormatException e) { sp = 1; }
        speed = Math.max(0.05, sp > 0 ? sp : 1);
        changed = paused != wasPaused || Math.abs(speed - wasSpeed) > 0.001;
        double pos = 0;
        for (String part : m.group(2).split(":")) pos = pos * 60 + Integer.parseInt(part);
        pos *= 1000;
        if (at == null) { at = pos; return null; }
        if (pos < at - 2500 || pos > at + 3500) {
            // A jump: leave a gap longer than any check looks back over.
            double from = t;
            boolean back = pos < at;
            t += 15000;
            at = pos;
            return new Jump(from, t + 1500, back);
        }
        // The bar only shows whole seconds: keep our guess inside it.
        if (at < pos) at = pos;
        if (at > pos + 1000) at = pos + 1000;
        return null;
    }

    /** Where the replay is, like "01:23" or "1:02:03". */
    String label() {
        long s = (long) Math.floor((at == null ? 0 : at) / 1000);
        long h = s / 3600, mm = (s / 60) % 60, ss = s % 60;
        return (h > 0 ? h + ":" + two(mm) : two(mm)) + ":" + two(ss);
    }

    private static String two(long v) { return v < 10 ? "0" + v : String.valueOf(v); }
}
