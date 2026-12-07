package prism.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Tab suggestions read from a command's usage text, for commands without their own completer.
 * {@code "[page | add|remove <name> | clear]"}: the first word is page, add, remove or clear (page is a
 * placeholder, so it isn't offered), and after add or remove comes a player's name.
 */
final class Usage {
    private Usage() {}

    /** Words that stand for something to type, not a word to type. */
    private static final Set<String> PLACEHOLDERS = new HashSet<>(Arrays.asList(
            "page", "reason", "text", "message", "msg", "number", "n", "amount", "seconds", "value", "key", "id", "url"));

    /** Suggestions for the last of {@code args} (the word being typed, maybe ""). */
    static List<String> words(String usage, List<String> args, Supplier<List<String>> players) {
        List<String> out = new ArrayList<>();
        if (usage == null || usage.trim().isEmpty() || args.isEmpty()) return out;
        String u = usage.trim();
        if (u.startsWith("[") && u.endsWith("]") && u.indexOf('[', 1) < 0) u = u.substring(1, u.length() - 1);
        int at = args.size() - 1;
        boolean names = false;
        for (String alt : u.split("\\s+\\|\\s+")) {
            String[] parts = alt.trim().split("\\s+");
            if (at >= parts.length) continue;
            if (at > 0 && !fits(parts[0], args.get(0))) continue;   // only if the word before fits this way of using it
            String part = parts[at];
            String bare = part.replaceAll("[\\[\\]<>]", "");
            if (isName(bare)) {
                names = true;
                continue;
            }
            if (part.contains("<")) continue;   // something to type
            for (String w : bare.split("\\|")) {
                w = w.trim();
                if (!w.isEmpty() && w.matches("[A-Za-z][\\w-]*") && !PLACEHOLDERS.contains(w.toLowerCase(Locale.ROOT)) && !out.contains(w)) out.add(w);
            }
        }
        if (names) for (String p : players.get()) if (!out.contains(p)) out.add(p);
        return out;
    }

    private static boolean fits(String part, String arg) {
        String bare = part.replaceAll("[\\[\\]<>]", "");
        if (part.contains("<") || isName(bare)) return true;   // anything typed there
        for (String w : bare.split("\\|")) if (w.trim().equalsIgnoreCase(arg)) return true;
        return false;
    }

    private static boolean isName(String w) {
        String l = w.toLowerCase(Locale.ROOT);
        return l.equals("name") || l.equals("player") || l.equals("nick") || l.equals("ign") || l.endsWith("player") || l.endsWith("name");
    }
}
