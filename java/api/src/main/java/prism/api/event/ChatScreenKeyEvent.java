package prism.api.event;

/**
 * A key typed on the open chat screen, before the chat box gets it. Cancel to keep it from the game
 * (Enter then sends nothing).
 */
public final class ChatScreenKeyEvent extends Cancellable {
    private final char character;
    private final int key;

    public ChatScreenKeyEvent(char character, int key) {
        this.character = character;
        this.key = key;
    }

    /** The character typed, or 0 for keys without one. */
    public char character() { return character; }
    /** The LWJGL key code (28 Enter, 1 Escape). */
    public int key() { return key; }
}
