package prism.api.alert;

/** One kind of alert, declared with {@link Alerts#kind}. Safe to use from any thread. */
public interface AlertKind {
    String id();

    String label();

    /**
     * The short word in front of the text on cards, when the table's label is too long for that
     * (e.g. label "Teammate finals and beds", tag "Teammate"). The label by default; "" shows none.
     * Returns this kind.
     */
    AlertKind tag(String tag);

    int color();

    /** Whether the player has this kind going to {@code route} right now. */
    boolean on(Route route);

    /** Higher shows first when there are more cards than fit; 0 by default. Returns this kind. */
    AlertKind priority(int priority);

    /**
     * The sound for {@link Route#SOUND}: a Minecraft 1.8.9 sound name ({@code "note.pling"} by
     * default, e.g. {@code "random.orb"}) and pitch (0.5 to 2). Returns this kind.
     */
    AlertKind sound(String name, float pitch);

    /** Starts an alert of this kind; nothing happens until {@link Alert#send()}. */
    Alert alert();

    /** Sends an alert about {@code player} (may be null) with one line of text. */
    default void send(String player, String text) { alert().player(player).text(text).send(); }
}
