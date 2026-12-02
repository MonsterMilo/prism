package prism.builtin.nicks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.json.Json;

/**
 * The number denicker: some kill messages show the killer's total ("was Nick's final #4,210") and
 * some bed lines the breaker's ("bed #812 destroyed by Nick"). Aurora finds the players whose
 * stats are that close; one name left over both numbers (or one very high number) names the nick.
 */
final class Numbers {
    static final Pattern FINAL = Pattern.compile("^\\w+ was ([\\w-]+)'s final #([\\d,]+)\\. FINAL KILL!$");
    static final Pattern BED = Pattern.compile("^(?:BED DESTRUCTION > )?\\w+ [Bb]ed was bed #([\\d,]+) destroyed by ([\\w-]+)!$");
    /** A number this high is one player's alone: no second number needed. */
    private static final long RARE_FINALS = 30_000, RARE_BEDS = 15_000;
    static final int MAX = 5;

    /** One number seen in chat. */
    static final class Seen {
        final String nick, kind;   // kind: "finals" or "beds"
        final long number;

        Seen(String nick, String kind, long number) {
            this.nick = nick;
            this.kind = kind;
            this.number = number;
        }
    }

    /** The number in a plain chat line, or null. */
    static Seen read(String line) {
        Matcher m = FINAL.matcher(line.trim());
        if (m.matches()) return new Seen(m.group(1), "finals", Long.parseLong(m.group(2).replace(",", "")));
        m = BED.matcher(line.trim());
        if (m.matches()) return new Seen(m.group(2), "beds", Long.parseLong(m.group(1).replace(",", "")));
        return null;
    }

    /** One nick's hunt: the names both numbers allow, closest first. */
    static final class Hunt {
        List<String> names;   // null until the first answer
        final Map<String, Long> off = new HashMap<>();
        boolean finals, beds, asking, done;

        /**
         * Takes Aurora's answer for one number. Returns the name when it's settled, "" when it's
         * still open, or null when nobody matches.
         */
        String take(Seen seen, Object reply) {
            List<String> matches = new ArrayList<>();
            Object data = Json.at(reply, "data");
            if (data instanceof List) {
                for (Object p : (List<?>) data) {
                    String name = Json.str(p, "name");
                    long d = Json.num(p, "distance", 1).longValue();
                    if (name == null || d > 0) continue;
                    matches.add(name);
                    off.merge(name.toLowerCase(Locale.ROOT), Math.abs(d), Long::sum);
                }
            }
            if (matches.isEmpty()) {
                done = true;
                names = new ArrayList<>();
                return null;
            }
            if (names == null) names = matches;
            else names.removeIf(n -> !contains(matches, n));
            if ("finals".equals(seen.kind)) finals = true;
            else beds = true;
            if (names.isEmpty()) {
                done = true;
                return null;
            }
            boolean rare = seen.number >= ("finals".equals(seen.kind) ? RARE_FINALS : RARE_BEDS);
            if ((finals && beds) || (rare && names.size() == 1)) {
                done = true;
                names.sort((a, b) -> Long.compare(off.getOrDefault(a.toLowerCase(Locale.ROOT), 0L),
                        off.getOrDefault(b.toLowerCase(Locale.ROOT), 0L)));
                return names.get(0);
            }
            return "";
        }

        /** Whether the answer is a guess among several names. */
        boolean several() { return names != null && names.size() > 1; }

        private static boolean contains(List<String> list, String name) {
            for (String s : list) if (s.equalsIgnoreCase(name)) return true;
            return false;
        }
    }
}
