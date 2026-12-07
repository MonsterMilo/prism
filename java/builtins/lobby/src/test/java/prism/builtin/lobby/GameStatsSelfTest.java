package prism.builtin.lobby;

import java.util.Arrays;
import java.util.List;

/** Checks Game stats' counting from Bed Wars lines and its party chat lines. Run by `gradle check`. */
public final class GameStatsSelfTest {
    private static int failed;

    public static void main(String[] args) {
        GameStats.Tally t = new GameStats.Tally(Arrays.asList("Tester", "Alice"));
        String[] game = {
            "Bob was killed by Tester.",
            "Carl was knocked into the void by Alice. FINAL KILL!",
            "Alice was shot by Bob.",
            "BED DESTRUCTION > Blue Bed was destroyed by Tester!",
            "BED DESTRUCTION > Your Bed was destroyed by Bob!",
            "Dan fell into the void. FINAL KILL!",
            "Alice: gg Tester was killed by me.",
            "Alicex was killed by Testerz.",
            "Alice disconnected.",
            "Tester fell into the void.",
        };
        for (String l : game) check(!t.line(l), "not the end: " + l);
        check(t.line("1st Killer - [MVP+] Tester - 1"), "end summary ends it");
        List<String> out = t.lines();
        check(out.equals(Arrays.asList("Game stats: Tester 1K 0F 1B 1D | Alice 0K 1F 0B 1D")), "one line: " + out);

        // four long names don't fit in one /pc line (100 characters): split, none over
        GameStats.Tally four = new GameStats.Tally(Arrays.asList("Sixteen_Chars_01", "Sixteen_Chars_02", "Sixteen_Chars_03", "Sixteen_Chars_04"));
        List<String> lines = four.lines();
        check(lines.size() == 2, "split in two: " + lines);
        for (String l : lines) check(("/pc " + l).length() <= GameStats.Tally.MAX_LINE, "fits: " + l);
        check(String.join(" ", lines).split("Sixteen_Chars_").length == 5, "everyone listed: " + lines);

        if (failed > 0) {
            System.out.println("game stats: " + failed + " check(s) failed");
            System.exit(1);
        }
        System.out.println("game stats: all checks passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            failed++;
            System.out.println("FAIL " + what);
        }
    }
}
