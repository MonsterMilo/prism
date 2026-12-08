package prism.api.lobby;

/**
 * What the built-in Pregame plugin decided about the Bed Wars pregame you just joined. Posted on
 * the client thread: {@link Kind#READY} once your own join line is handled and the lobby wasn't
 * dodged for being open, {@link Kind#DODGED} when Auto Dodge leaves it. Lets other plugins (the
 * sniper finder) skip work for a lobby you're leaving.
 * <p>May change in a minor version.
 */
public final class PregameEvent {
    public enum Kind { READY, DODGED }

    private final Kind kind;
    private final String reason;

    public PregameEvent(Kind kind, String reason) {
        this.kind = kind;
        this.reason = reason == null ? "" : reason;
    }

    public Kind kind() { return kind; }

    /** Why it dodged, without colours (empty for READY). */
    public String reason() { return reason; }
}
