package prism.api.event;

/**
 * The server showed a title or subtitle in the middle of the screen (Hypixel's "VICTORY!",
 * "GAME OVER!", respawn countdowns...). Runs on the client thread. Information only: the game shows it.
 */
public final class TitleEvent {
    public enum Kind {
        /** The big line. */
        TITLE,
        /** The smaller line under it. */
        SUBTITLE
    }

    private final Kind kind;
    private final String text, formatted;

    public TitleEvent(Kind kind, String text, String formatted) {
        this.kind = kind;
        this.text = text;
        this.formatted = formatted;
    }

    public Kind kind() { return kind; }

    /** The text without colour codes, e.g. {@code "VICTORY!"}. */
    public String text() { return text; }

    /** The text with {@code §} colour codes. */
    public String formatted() { return formatted; }
}
