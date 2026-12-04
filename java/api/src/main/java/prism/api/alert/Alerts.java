package prism.api.alert;

/**
 * Alerts: things the player should notice (a nick in the lobby, a cheat flag). A plugin declares
 * each kind once; the player picks where each kind goes (card, chat, sound, party chat) in a table
 * on the plugin's settings page. Prism shows them in the same style for every plugin:
 *
 * <pre>{@code
 * AlertKind nick = ctx.alerts().kind("nick", "Nick", 0xFFFFAA00, Route.CARD, Route.SOUND);
 * nick.send("Notch", "is nicked");
 * nick.alert().player("Notch").text("is nicked").party("Notch is nicked").send();
 * }</pre>
 *
 * The table is the settings section {@code "alerts"}, so a plugin can't use that section key itself.
 */
public interface Alerts {
    /**
     * Declares a kind of alert (or returns the one already declared under {@code id}). {@code on}
     * are the routes it uses until the player changes them.
     *
     * @param id    letters, digits, {@code -} or {@code _}
     * @param label the row in the table and the word on cards ({@link AlertKind#tag} for a shorter one), e.g. "Nick"
     * @param color 0xAARRGGBB, the card's stripe and the chat label's colour
     */
    AlertKind kind(String id, String label, int color, Route... on);
}
