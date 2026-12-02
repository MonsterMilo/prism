package org.lwjgl.input;

/** Stand-in: the wheel turns only when a test asks (one event, then back to 0). */
public final class Mouse {
    private Mouse() {}
    public static int wheel;
    public static int getEventDWheel() { return wheel; }
}
