package prism.core.menu;

/** Names of LWJGL 2 key codes. */
public final class Keys {
    private Keys() {}

    private static final String[] NAMES = new String[256];

    static {
        String[][] t = {
            {"1", "Escape"}, {"14", "Backspace"}, {"15", "Tab"}, {"28", "Enter"}, {"29", "Left Ctrl"},
            {"42", "Left Shift"}, {"54", "Right Shift"}, {"56", "Left Alt"}, {"57", "Space"},
            {"58", "Caps Lock"}, {"69", "Num Lock"}, {"70", "Scroll Lock"}, {"156", "Numpad Enter"},
            {"157", "Right Ctrl"}, {"184", "Right Alt"}, {"197", "Pause"}, {"199", "Home"}, {"200", "Up"},
            {"201", "Page Up"}, {"203", "Left"}, {"205", "Right"}, {"207", "End"}, {"208", "Down"},
            {"209", "Page Down"}, {"210", "Insert"}, {"211", "Delete"}, {"12", "-"}, {"13", "="},
            {"26", "["}, {"27", "]"}, {"39", ";"}, {"40", "'"}, {"41", "`"}, {"43", "\\"}, {"51", ","},
            {"52", "."}, {"53", "/"}, {"55", "Numpad *"}, {"74", "Numpad -"}, {"78", "Numpad +"},
            {"83", "Numpad ."}, {"181", "Numpad /"}, {"87", "F11"}, {"88", "F12"},
        };
        for (String[] e : t) NAMES[Integer.parseInt(e[0])] = e[1];
        for (int i = 0; i < 9; i++) NAMES[2 + i] = String.valueOf(i + 1);
        NAMES[11] = "0";
        String rows = "QWERTYUIOP";
        for (int i = 0; i < rows.length(); i++) NAMES[16 + i] = String.valueOf(rows.charAt(i));
        rows = "ASDFGHJKL";
        for (int i = 0; i < rows.length(); i++) NAMES[30 + i] = String.valueOf(rows.charAt(i));
        rows = "ZXCVBNM";
        for (int i = 0; i < rows.length(); i++) NAMES[44 + i] = String.valueOf(rows.charAt(i));
        for (int i = 0; i < 10; i++) NAMES[59 + i] = "F" + (i + 1);
        int[] pad = {71, 72, 73, 75, 76, 77, 79, 80, 81, 82};
        String[] padNames = {"7", "8", "9", "4", "5", "6", "1", "2", "3", "0"};
        for (int i = 0; i < pad.length; i++) NAMES[pad[i]] = "Numpad " + padNames[i];
    }

    public static String name(int code) {
        if (code == 0) return "None";
        if (code > 0 && code < NAMES.length && NAMES[code] != null) return NAMES[code];
        return "Key " + code;
    }

    /** Held keys send repeated presses while true (like chat); off again when a Prism screen closes. */
    static void repeat(boolean on) {
        try {
            org.lwjgl.input.Keyboard.enableRepeatEvents(on);
        } catch (Throwable t) {   // no LWJGL 2 keyboard on this client
        }
    }

    /** True for a press the keyboard repeated because the key is held. */
    static boolean repeated() {
        try {
            return org.lwjgl.input.Keyboard.isRepeatEvent();
        } catch (Throwable t) {
            return false;
        }
    }
}
