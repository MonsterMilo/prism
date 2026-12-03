package prism.api.event;

/**
 * The chat screen is open and was just drawn, every frame. Draw over it with
 * {@code ctx.game().draw()}. Sizes and the mouse are in GUI-scaled pixels.
 */
public final class ChatScreenDrawEvent {
    private final int mouseX, mouseY, width, height;

    public ChatScreenDrawEvent(int mouseX, int mouseY, int width, int height) {
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        this.width = width;
        this.height = height;
    }

    public int mouseX() { return mouseX; }
    public int mouseY() { return mouseY; }
    public int width() { return width; }
    public int height() { return height; }
}
