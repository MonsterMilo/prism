package prism.api.game;

/** Helpers for text with Minecraft {@code §} colour codes. */
public final class Text {
    private Text() {}

    /** The text without colour and style codes. */
    public static String plain(String formatted) {
        if (formatted == null || formatted.indexOf('§') < 0) return formatted;
        StringBuilder b = new StringBuilder(formatted.length());
        for (int i = 0; i < formatted.length(); i++) {
            char c = formatted.charAt(i);
            if (c == '§') i++;
            else b.append(c);
        }
        return b.toString();
    }

    /** The last colour code (0-9, a-f) in the text, or {@code 0} if there is none. */
    public static char lastColor(String formatted) {
        if (formatted == null) return 0;
        for (int i = formatted.length() - 2; i >= 0; i--) {
            if (formatted.charAt(i) != '§') continue;
            char c = Character.toLowerCase(formatted.charAt(i + 1));
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) return c;
        }
        return 0;
    }
}
