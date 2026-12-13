package prism.builtin.lobby;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Checks who a pregame quit line is, with timings from Milo's recordings. Run by `gradle check`. */
public final class LeaversSelfTest {
    private static int failed;

    public static void main(String[] args) {
        // the usual: the tab entry goes in the same ms as the quit line
        check(LobbyPlugin.leavers(times(1000), gone("a", 1000)).equals(Arrays.asList("a")), "same ms");
        // the entry can go after the quit line (seen up to 38 ms; plus up to a tick until the next scan)
        check(LobbyPlugin.leavers(times(1000), gone("a", 1090)).equals(Arrays.asList("a")), "after the line");
        // a party of 3 leaving, lines and entries interleaved
        List<String> three = LobbyPlugin.leavers(times(5000, 5001, 5036), gone("a", 5000, "b", 5001, "c", 5050));
        check(three.size() == 3 && three.containsAll(Arrays.asList("a", "b", "c")), "party of 3");
        // an entry long before or after isn't the leaver
        check(LobbyPlugin.leavers(times(1000), gone("old", 300, "later", 1600)).isEmpty(), "too far");
        // two quits, one entry: only one leaver is named
        check(LobbyPlugin.leavers(times(1000, 1030), gone("a", 1000)).size() == 1, "one entry, one leaver");
        if (failed > 0) {
            System.err.println(failed + " failed");
            System.exit(1);
        }
        System.out.println("LeaversSelfTest ok");
    }

    private static List<Long> times(long... at) {
        List<Long> out = new ArrayList<>();
        for (long t : at) out.add(t);
        return out;
    }

    private static List<LobbyPlugin.Seen> gone(Object... pairs) {
        List<LobbyPlugin.Seen> out = new ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) out.add(new LobbyPlugin.Seen((String) pairs[i], ((Number) pairs[i + 1]).longValue()));
        return out;
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + what);
        }
    }
}
