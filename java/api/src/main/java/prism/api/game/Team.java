package prism.api.game;

/** A scoreboard team. Servers use them for name colours and tags (e.g. Bed Wars team colours). */
public interface Team {
    /** The team's internal name. */
    String name();

    /** Shown before member names, with {@code §} colour codes. */
    String prefix();

    /** Shown after member names, with {@code §} colour codes. */
    String suffix();

    /**
     * The last colour code in the prefix (e.g. {@code 'c'} for red), or {@code 0} if there is none.
     * The colour member names are shown in.
     */
    char color();
}
