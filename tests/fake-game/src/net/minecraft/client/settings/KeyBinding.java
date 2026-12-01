package net.minecraft.client.settings;
public class KeyBinding {
    public static void setKeyBindState(int keyCode, boolean pressed) {
        System.out.println("GAME KEY " + keyCode + " " + pressed);
    }
    /** Counts a press (what isPressed() reads: attack, use, inventory, hotbar...). */
    public static void onTick(int keyCode) {
        System.out.println("GAME PRESS " + keyCode);
    }
}
