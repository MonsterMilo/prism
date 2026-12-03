package prism.builtin.helpers;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The game's clock: how long until beds go, Sudden Death and the end. Hypixel's sidebar only shows
 * the next event ("Diamond II in 4:59"); with the usual schedule that tells how far the game is,
 * and so when every later event comes. Until the sidebar says, it counts from the start line.
 */
final class Clock {
    /** Hypixel's events and when they come, in seconds from the start. */
    private static final String[] EVENTS = {"Diamond II", "Emerald II", "Diamond III", "Emerald III", "Bed gone", "Sudden Death", "Game End"};
    private static final int[] AT = {6 * 60, 12 * 60, 18 * 60, 24 * 60, 30 * 60, 40 * 60, 50 * 60};
    /** The ones shown, with how they're named. */
    private static final int[] SHOWN = {4, 5, 6};
    private static final String[] NAMES = {"Beds gone", "Sudden death", "Game end"};
    private static final Pattern LINE = Pattern.compile("^(.+?) in (\\d+):(\\d\\d)$");

    /** When the game started (ms), or 0 when not in one. */
    private long started;

    void start(long now) { started = now; }

    void stop() { started = 0; }

    boolean running() { return started != 0; }

    /** The sidebar's lines: the next event's countdown puts the start right. */
    void sidebar(List<String> lines, long now) {
        if (lines == null) return;
        for (String raw : lines) {
            Matcher m = LINE.matcher(Gens.plain(raw));
            if (!m.matches()) continue;
            for (int i = 0; i < EVENTS.length; i++) {
                String name = m.group(1).equalsIgnoreCase("Bed Destruction") ? "Bed gone" : m.group(1);
                if (!EVENTS[i].equalsIgnoreCase(name)) continue;
                long left = Integer.parseInt(m.group(2)) * 60_000L + Integer.parseInt(m.group(3)) * 1000L;
                long start = now + left - AT[i] * 1000L;
                if (started == 0 || Math.abs(start - started) > 1500) started = start;   // joined late: from here
                return;
            }
        }
    }

    /** "Beds gone 23:41" and the rest still to come. */
    List<String[]> upcoming(long now) {
        List<String[]> out = new ArrayList<>();
        if (started == 0) return out;
        long since = (now - started) / 1000;
        for (int j = 0; j < SHOWN.length; j++) {
            long left = AT[SHOWN[j]] - since;
            if (left > 0) out.add(new String[] {NAMES[j], time(left)});
        }
        return out;
    }

    static String time(long seconds) {
        return seconds / 60 + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
    }
}
