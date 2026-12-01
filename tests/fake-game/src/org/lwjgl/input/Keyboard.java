package org.lwjgl.input;

/** Stand-in: the test holds keys down through Minecraft's "hold" flag. */
public final class Keyboard {
    private Keyboard() {}
    public static volatile int held = -1;
    public static boolean isKeyDown(int key) { return key == held; }
}
