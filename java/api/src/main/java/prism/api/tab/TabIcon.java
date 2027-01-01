package prism.api.tab;

import java.util.Locale;

/**
 * A small icon after a player's name in the tab list (see {@link TabList#icons}): one of Prism's
 * Material Design Icons, by the name Cubelify and blacklists use ({@code "mdi-alert-decagram"}, with or
 * without {@code mdi-}), in a colour. {@link TabList#hasIcon} says which names Prism has.
 */
public final class TabIcon {
    private final String name;
    private final int rgb;

    private TabIcon(String name, int rgb) {
        this.name = name;
        this.rgb = rgb & 0xFFFFFF;
    }

    /** The icon called {@code name} in the colour {@code rgb} (0xRRGGBB). */
    public static TabIcon of(String name, int rgb) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("icon name is empty");
        String n = name.trim().toLowerCase(Locale.ROOT);
        return new TabIcon(n.startsWith("mdi-") ? n.substring(4) : n, rgb);
    }

    /** The icon's name, without {@code mdi-}. */
    public String name() { return name; }

    /** The colour, 0xRRGGBB. */
    public int rgb() { return rgb; }

    @Override public boolean equals(Object o) { return o instanceof TabIcon && ((TabIcon) o).name.equals(name) && ((TabIcon) o).rgb == rgb; }
    @Override public int hashCode() { return name.hashCode() * 31 + rgb; }
    @Override public String toString() { return String.format("%s #%06x", name, rgb); }
}
