package prism.api.event;

/** A mouse click on the open chat screen, in GUI-scaled pixels. Cancel to keep it from the game. */
public final class ChatScreenClickEvent extends Cancellable {
    private final int x, y, button;

    public ChatScreenClickEvent(int x, int y, int button) {
        this.x = x;
        this.y = y;
        this.button = button;
    }

    public int x() { return x; }
    public int y() { return y; }
    /** 0 left, 1 right, 2 middle. */
    public int button() { return button; }
}
