package prism.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Chat lines Prism and plugins sent with Game.sendChat (an auto party chat line, say), kept a short
 * while so the server's echo of each ("Party > [MVP+] You: text") can be told apart from what you
 * typed. Each send marks one echo: the next line that ends in ": " + the text, with your name before it.
 */
final class SentChat {
    /** How long to wait for an echo; Hypixel's comes well within this, even in lag. */
    static final long WAIT_MS = 15_000;
    /** The game cuts what it sends at 100 characters. */
    private static final int MAX = 100;
    private static final int KEEP = 64;
    /** Chat commands whose words after the command are the text: one word ("/pc hi") or two ("/p chat hi"). */
    private static final java.util.Set<String> ONE = new java.util.HashSet<>(java.util.Arrays.asList(
            "pc", "pchat", "gc", "gchat", "oc", "ochat", "ac", "achat", "shout", "r", "reply"));
    private static final java.util.Set<String> TWO = new java.util.HashSet<>(java.util.Arrays.asList(
            "msg", "w", "tell", "message", "whisper"));
    private static final java.util.Set<String> CHAT_AFTER = new java.util.HashSet<>(java.util.Arrays.asList(
            "p", "party", "g", "guild"));

    private static final class Sent {
        final String text;
        final long at;

        Sent(String text, long at) { this.text = text; this.at = at; }
    }

    private final List<Sent> sent = new ArrayList<>();

    /** Game.sendChat sent this (a command or plain chat). */
    synchronized void sent(String message, long now) {
        String text = textOf(message);
        if (text == null) return;
        drop(now);
        if (sent.size() >= KEEP) sent.remove(0);
        sent.add(new Sent(text, now));
    }

    /** Whether this received line (no colour codes) is the echo of something sent, and if so forgets that send. */
    boolean echo(String line, Supplier<List<String>> myNames) {
        return echo(line, myNames, System.currentTimeMillis());
    }

    synchronized boolean echo(String line, Supplier<List<String>> myNames, long now) {
        drop(now);
        if (sent.isEmpty() || line == null) return false;
        String l = squash(line);
        List<String> names = null;
        for (Iterator<Sent> it = sent.iterator(); it.hasNext(); ) {
            Sent s = it.next();
            String end = ": " + s.text;
            if (!l.endsWith(end)) continue;
            if (names == null) names = names(myNames);
            if (!names.isEmpty() && !hasName(l.substring(0, l.length() - end.length()), names)) continue;
            it.remove();
            return true;
        }
        return false;
    }

    private void drop(long now) {
        sent.removeIf(s -> now - s.at > WAIT_MS);
    }

    /** The text the server will show for this message, or null for a command that shows none. */
    static String textOf(String message) {
        if (message == null) return null;
        String m = message.length() > MAX ? message.substring(0, MAX) : message;
        if (!m.startsWith("/")) return blankToNull(squash(m));
        String[] w = squash(m.substring(1)).split(" ", 4);
        String cmd = w[0].toLowerCase(Locale.ROOT);
        if (ONE.contains(cmd)) return w.length < 2 ? null : blankToNull(rest(w, 1));
        if (TWO.contains(cmd)) return w.length < 3 ? null : blankToNull(rest(w, 2));
        if (CHAT_AFTER.contains(cmd) && w.length >= 3 && w[1].equalsIgnoreCase("chat")) return blankToNull(rest(w, 2));
        return null;
    }

    private static String rest(String[] w, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < w.length; i++) b.append(i > from ? " " : "").append(w[i]);
        return b.toString();
    }

    private static String blankToNull(String s) { return s.isEmpty() ? null : s; }

    /** Trimmed, runs of spaces as one. */
    static String squash(String s) { return s.trim().replaceAll("\\s+", " "); }

    private static List<String> names(Supplier<List<String>> myNames) {
        try {
            List<String> n = myNames.get();
            return n == null ? java.util.Collections.<String>emptyList() : n;
        } catch (RuntimeException e) {
            return java.util.Collections.emptyList();   // not in a world: any sender, then
        }
    }

    /** Whether one of the names is a whole word in the part before the colon ("Party > [MVP+] Name"). */
    private static boolean hasName(String before, List<String> names) {
        for (String n : names) {
            if (n == null || n.isEmpty()) continue;
            int i = -1;
            while ((i = before.indexOf(n, i + 1)) >= 0) {
                int e = i + n.length();
                if ((i == 0 || !word(before.charAt(i - 1))) && (e == before.length() || !word(before.charAt(e)))) return true;
            }
        }
        return false;
    }

    private static boolean word(char c) { return Character.isLetterOrDigit(c) || c == '_'; }
}
