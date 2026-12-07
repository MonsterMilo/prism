package prism.api.alert;

/**
 * One alert being built. Every part is optional. Text may use {@code §} colour codes (party chat
 * gets them stripped). Alerts about the same player share one card while it's showing.
 */
public interface Alert {
    /** Who it's about: the card's title, and alerts about the same player join one card. */
    Alert player(String name);

    /** The line shown on the card and in chat, read after the player's name: "is nicked". */
    Alert text(String text);

    /** The chat line instead of the usual "[Prism] player text". */
    Alert chat(String line);

    /** Text shown when the mouse is over the chat line ({@code §} colours, {@code \n} for lines). */
    Alert hover(String text);

    /** Buttons at the end of the chat line (see {@link prism.api.Game#chat(String, String, prism.api.chat.Button...)}). */
    default Alert buttons(prism.api.chat.Button... buttons) { return this; }
    /**
     * The party chat message instead of the usual "[Prism] player text". Null sends none. Longer
     * than 96 characters is cut, since the game cuts chat messages at 100.
     */
    Alert party(String message);

    /** How long the card shows, in milliseconds (the player's setting by default). */
    Alert duration(int millis);

    /** Shows it on every route the player has on for this kind. */
    void send();
}
