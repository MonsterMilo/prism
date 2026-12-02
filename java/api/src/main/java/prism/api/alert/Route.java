package prism.api.alert;

/** Where an alert can go. The player picks these per kind of alert. */
public enum Route {
    /** A card on screen (the "Alert cards" HUD piece). */
    CARD("Card"),
    /** A line in the player's own chat. */
    CHAT("Chat"),
    /** A short sound. */
    SOUND("Sound"),
    /** A message in party chat, sent with {@code /pc}. */
    PARTY("Party chat");

    private final String label;

    Route(String label) { this.label = label; }

    @Override
    public String toString() { return label; }
}
