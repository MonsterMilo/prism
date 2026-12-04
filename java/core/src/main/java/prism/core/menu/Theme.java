package prism.core.menu;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A colour palette for the menu. The shape (frosted glass, rounded corners, Inter) is the same in
 * every theme; only the colours change. Colours are ARGB; window, sidebar and card colours may be
 * see-through, since the blurred game shows behind them.
 */
final class Theme {
    final String name;
    final boolean light;
    int dim;                       // over the whole screen, behind the window
    int window, sidebar, border;   // border 0 = none
    int card, cardBorder, rowHover;
    int text, muted, faint, section;
    int accent, accentText, accentHover;
    int track, knob, knobOff;
    int ctrl, ctrlBorder, ctrlHover;
    int navActive, navActiveText, navActiveBorder, navHover, navText;
    int shadow;                    // soft shadow under the window and active items, 0 = none
    int glow;                      // glow around accent things (neon), 0 = none
    int good = 0xFF3DBE6E, bad = 0xFFE5484D;
    int[] topLine;                 // a thin gradient along the top of the window, or null
    int[] gem;                     // logo colours (top, left, bottom, right), null = accent

    private Theme(String name, boolean light) {
        this.name = name;
        this.light = light;
    }

    static final Theme FROST = frost(), CLASSIC = classic(), NEON = neon(), MIDNIGHT = midnight(), COZY = cozy(), MONO = mono();
    static final List<Theme> ALL = Collections.unmodifiableList(Arrays.asList(FROST, CLASSIC, NEON, MIDNIGHT, COZY, MONO));

    /** The theme with this name (any case); Classic (the default) if there's none. */
    static Theme named(String name) {
        for (Theme t : ALL) if (t.name.equalsIgnoreCase(name)) return t;
        return CLASSIC;
    }

    /** Names, for the Theme setting. */
    static String[] names() {
        String[] out = new String[ALL.size()];
        for (int i = 0; i < out.length; i++) out[i] = ALL.get(i).name;
        return out;
    }

    private static Theme frost() {
        Theme t = new Theme("Frost", true);
        t.dim = 0x2EDCE6F2;
        t.window = 0xC7F6F8FC;
        t.sidebar = 0x59FFFFFF;
        t.border = 0xB3FFFFFF;
        t.card = 0xBFFFFFFF;
        t.cardBorder = 0xE6FFFFFF;
        t.rowHover = 0x0D0F1A2A;
        t.text = 0xFF0F1A2A;
        t.muted = 0xFF56637A;
        t.faint = 0xFF7D889A;
        t.section = 0xFF56637A;
        t.accent = 0xFF2F6BFF;
        t.accentText = 0xFFFFFFFF;
        t.accentHover = 0xFF4C80FF;
        t.track = 0x260F1A2A;
        t.knob = 0xFFFFFFFF;
        t.knobOff = 0xFFFFFFFF;
        t.ctrl = 0x120F1A2A;
        t.ctrlBorder = 0x0F0F1A2A;
        t.ctrlHover = 0x1F0F1A2A;
        t.navActive = 0xFFFFFFFF;
        t.navActiveText = 0xFF0F1A2A;
        t.navHover = 0x66FFFFFF;
        t.navText = 0xFF3E4A5C;
        t.shadow = 0x2E14284F;
        return t;
    }

    private static Theme classic() {
        Theme t = new Theme("Classic", false);
        t.dim = 0x55000000;
        t.window = 0xEB17141F;
        t.sidebar = 0x8C0D0B13;
        t.border = 0x332B2738;
        t.card = 0xD9221E2D;
        t.cardBorder = 0;
        t.rowHover = 0x0FFFFFFF;
        t.text = 0xFFEDEAF5;
        t.muted = 0xFF9A94A8;
        t.faint = 0xFF6A647A;
        t.section = 0xFFB37DFF;
        t.accent = 0xFFB37DFF;
        t.accentText = 0xFF1A1426;
        t.accentHover = 0xFFC293FF;
        t.track = 0xFF3A3548;
        t.knob = 0xFFFFFFFF;
        t.knobOff = 0xFFD8D3E3;
        t.ctrl = 0xFF16131E;
        t.ctrlBorder = 0xFF3A3548;
        t.ctrlHover = 0xFF2A2538;
        t.navActive = 0xFF3B2D57;
        t.navActiveText = 0xFFFFFFFF;
        t.navHover = 0x14FFFFFF;
        t.navText = 0xFFCFCADB;
        t.shadow = 0x59000000;
        t.topLine = new int[] {0xFFFF7AD9, 0xFF9B6BFF, 0xFF4FD1FF};
        t.gem = new int[] {0xFF9B6BFF, 0xFFFF7AD9, 0xFF9B6BFF, 0xFF4FD1FF};
        return t;
    }

    private static Theme neon() {
        Theme t = new Theme("Neon", false);
        t.dim = 0xB304020E;
        t.window = 0xE608061A;
        t.sidebar = 0x0FFF3DCB;
        t.border = 0xFF22E4FF;
        t.card = 0x0F22E4FF;
        t.cardBorder = 0x4D22E4FF;
        t.rowHover = 0x1422E4FF;
        t.text = 0xFFE8F9FF;
        t.muted = 0xFF84A8B9;
        t.faint = 0xFF56717F;
        t.section = 0xFFFF3DCB;
        t.accent = 0xFF22E4FF;
        t.accentText = 0xFF04020E;
        t.accentHover = 0xFF6BEFFF;
        t.track = 0xFF1C2A3A;
        t.knob = 0xFFE8F9FF;
        t.knobOff = 0xFF5B7384;
        t.ctrl = 0xFF05030F;
        t.ctrlBorder = 0x6622E4FF;
        t.ctrlHover = 0xFF0C1626;
        t.navActive = 0x1F22E4FF;
        t.navActiveText = 0xFF22E4FF;
        t.navActiveBorder = 0xFF22E4FF;
        t.navHover = 0x0F22E4FF;
        t.navText = 0xFF9EC3D3;
        t.glow = 0xFF22E4FF;
        t.gem = new int[] {0xFFFF3DCB, 0xFF22E4FF, 0xFFFF3DCB, 0xFF22E4FF};
        return t;
    }

    private static Theme midnight() {
        Theme t = new Theme("Midnight", false);
        t.dim = 0x99050812;
        t.window = 0xEB0E1322;
        t.sidebar = 0x800A0E1A;
        t.border = 0x73D8B46A;
        t.card = 0xD9121829;
        t.cardBorder = 0x2ED8B46A;
        t.rowHover = 0x0FD8B46A;
        t.text = 0xFFEDE7DA;
        t.muted = 0xFF9AA0B2;
        t.faint = 0xFF656B7E;
        t.section = 0xFFD8B46A;
        t.accent = 0xFFD8B46A;
        t.accentText = 0xFF141008;
        t.accentHover = 0xFFE6C788;
        t.track = 0xFF262E44;
        t.knob = 0xFF0E1322;
        t.knobOff = 0xFF9AA0B2;
        t.ctrl = 0xFF0A0E1A;
        t.ctrlBorder = 0x40D8B46A;
        t.ctrlHover = 0xFF161D30;
        t.navActive = 0x1FD8B46A;
        t.navActiveText = 0xFFD8B46A;
        t.navActiveBorder = 0x66D8B46A;
        t.navHover = 0x0FD8B46A;
        t.navText = 0xFFC7C2B6;
        t.shadow = 0x66000000;
        return t;
    }

    private static Theme cozy() {
        Theme t = new Theme("Cozy", true);
        t.dim = 0x473C2414;
        t.window = 0xF2FFF7EC;
        t.sidebar = 0xCCFBEBD8;
        t.border = 0;
        t.card = 0xFFFFFFFF;
        t.cardBorder = 0;
        t.rowHover = 0x0F8C5A3C;
        t.text = 0xFF4A3328;
        t.muted = 0xFF8A6E60;
        t.faint = 0xFFAA9083;
        t.section = 0xFFB5603A;
        t.accent = 0xFFF08A5D;
        t.accentText = 0xFFFFFFFF;
        t.accentHover = 0xFFF49E78;
        t.track = 0xFFEBDCCB;
        t.knob = 0xFFFFFFFF;
        t.knobOff = 0xFFFFFFFF;
        t.ctrl = 0xFFFBEBD8;
        t.ctrlBorder = 0;
        t.ctrlHover = 0xFFF5DEC6;
        t.navActive = 0xFFFFFFFF;
        t.navActiveText = 0xFF4A3328;
        t.navHover = 0x80FFFFFF;
        t.navText = 0xFF6E5244;
        t.shadow = 0x338C5A3C;
        return t;
    }

    private static Theme mono() {
        Theme t = new Theme("Mono", true);
        t.dim = 0x73000000;
        t.window = 0xF7FFFFFF;
        t.sidebar = 0xFFFFFFFF;
        t.border = 0xFF111111;
        t.card = 0xFFF2F2F2;
        t.cardBorder = 0;
        t.rowHover = 0x0F000000;
        t.text = 0xFF111111;
        t.muted = 0xFF5E5E5E;
        t.faint = 0xFF8E8E8E;
        t.section = 0xFF111111;
        t.accent = 0xFFFF3B30;
        t.accentText = 0xFFFFFFFF;
        t.accentHover = 0xFFFF5A50;
        t.track = 0xFFD4D4D4;
        t.knob = 0xFFFFFFFF;
        t.knobOff = 0xFFFFFFFF;
        t.ctrl = 0xFFFFFFFF;
        t.ctrlBorder = 0xFF111111;
        t.ctrlHover = 0xFFF0F0F0;
        t.navActive = 0xFF111111;
        t.navActiveText = 0xFFFFFFFF;
        t.navHover = 0xFFF0F0F0;
        t.navText = 0xFF111111;
        t.shadow = 0x40000000;
        t.gem = new int[] {0xFF111111, 0xFF111111, 0xFF111111, 0xFF111111};
        return t;
    }
}
