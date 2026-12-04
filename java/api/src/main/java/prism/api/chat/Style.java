package prism.api.chat;

/**
 * Prism's chat style, so every line Prism and its plugins show looks like one thing. Use it with
 * {@link prism.api.Game#say(String)}, which starts the line with {@link #TAG}.
 *
 * <ul>
 * <li>The sentence is grey ({@link #TEXT}); only names, values and the key word get colour.</li>
 * <li>Players are always in their team colour ({@link prism.api.Game#name(String)}), teammates and
 * cheaters too. What they are is said in words and tags, never by recolouring the name.</li>
 * <li>Values: yellow numbers ({@link #NUMBER}), light purple places ({@link #PLACE}), green good,
 * red bad, white for anything else ({@link #VALUE}).</li>
 * <li>Where it came from goes last in dark grey brackets: {@link #source(String)}.</li>
 * <li>A title and its subject are split by {@link #SEP} (»), a name and its detail by {@link #DASH}.</li>
 * <li>Lists: a title line, then {@link #RULE}, then {@link #row(String, boolean)} for each row.</li>
 * <li>Warnings start with {@link #WARN}. Errors are red from start to end.</li>
 * <li>Hover boxes: a title in the feature's colour, {@link #HOVER_RULE}, then {@code label: value}
 * rows, with "Click to ..." last in dark grey.</li>
 * </ul>
 *
 * <pre>
 * game.say(game.name("Bob") + " is a " + Style.BAD + "Sniper" + Style.source("Urchin"));
 * game.say("Cheat checks" + Style.SEP + game.name("Bob"));
 * game.say(Style.RULE);
 * game.say(Style.row("Scaffold" + Style.DASH + Style.GOOD + "clean", true));
 * </pre>
 */
public final class Style {
    private Style() {}

    /**
     * How every line starts: {@code [Prism]}. In the chat box Prism draws the word as a smooth
     * aqua, blue and pink blend; anywhere else it shows in these two colours.
     */
    public static final String TAG = "§8[§bPri§dsm§8] §r";

    /** The sentence: grey. */
    public static final String TEXT = "§7";
    /** Separators, sources and rules: dark grey. */
    public static final String DIM = "§8";
    /** A value that isn't a number, a place, good or bad (a real name, a setting): white. */
    public static final String VALUE = "§f";
    /** Numbers and counts: yellow. */
    public static final String NUMBER = "§e";
    /** Maps and places: light purple. */
    public static final String PLACE = "§d";
    /** Something good (clean, on, done): green. */
    public static final String GOOD = "§a";
    /** Something bad (a cheater's tag, an error, off): red. */
    public static final String BAD = "§c";

    /** Between a title and its subject: {@code Title » subject}. */
    public static final String SEP = " §8» §7";
    /** Between a name and its detail: {@code name - detail}. */
    public static final String DASH = " §8- §7";
    /** Starts a warning: a yellow ⚠. */
    public static final String WARN = "§e⚠ §7";
    /** The line under a list's title. */
    public static final String RULE = "§8§m                                        ";
    /** The line under a hover box's title. */
    public static final String HOVER_RULE = "§8§m                              ";

    /** Where something came from, last on the line: {@code  (Urchin)}. */
    public static String source(String where) {
        return " §8(" + where + ")";
    }

    /** One row of a list: {@code ├ text}, or {@code └ text} for the last one (the game draws these two cleanly). */
    public static String row(String text, boolean last) {
        return (last ? "§8└ " : "§8├ ") + TEXT + text;
    }

    /** A stat: its label and value share a colour, e.g. {@code stat(Style.NUMBER, "WS", 4)}. */
    public static String stat(String color, String label, Object value) {
        return color + label + ": " + value;
    }

    /** Text without its colour codes. */
    public static String plain(String text) {
        return text == null ? "" : text.replaceAll("§.", "");
    }
}
