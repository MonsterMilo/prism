package prism.builtin.visuals;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

import prism.api.Draw;
import prism.api.chat.ChatBox;
import prism.api.event.ChatScreenClickEvent;
import prism.api.event.ChatScreenDrawEvent;
import prism.api.event.ChatScreenKeyEvent;

/**
 * Chat tabs on the chat's input line while it's open: All, then Party and Guild (either or both), and
 * Search. A tab that's not shown gets a dot when a message for it comes.
 * Search filters the chat by what's typed (Enter doesn't send while searching).
 */
final class Tabs {
    static final int HEIGHT = 11, GAP = 2, PAD = 4;
    private static final int SHOWN_BG = 0xB034343E, HIDDEN_BG = 0x80101014;   // see-through, like the chat box
    private static final int DOT = 0xFFFF5555;
    private static final String ALL = "All", SEARCH = "Search", PRISM = "[Prism] ";

    /** The kinds picked; empty is All. */
    private final Set<Kind> shown = EnumSet.noneOf(Kind.class);
    private final Set<Kind> unread = EnumSet.noneOf(Kind.class);
    private boolean searching;
    private String query = "";
    private ChatBox chat;
    boolean tabs, search;

    void chat(ChatBox chat) { this.chat = chat; }

    /** Whether a message shows with the tabs picked and the search typed. */
    boolean visible(String text) {
        // Prism's own lines are answers to you (commands, alerts): every tab shows them
        if (tabs && !shown.isEmpty() && !text.startsWith(PRISM) && !shown.contains(Kind.of(text))) return false;
        return !searching || query.isEmpty() || text.toLowerCase(Locale.ROOT).contains(query);
    }

    /** A server message came: a dot on its tab if it's hidden now. */
    void arrived(String text) {
        if (!tabs || shown.isEmpty() || text.startsWith(PRISM)) return;
        Kind k = Kind.of(text);
        if (!shown.contains(k) && (k == Kind.PARTY || k == Kind.GUILD)) unread.add(k);
    }

    /** Back to All (the tabs were turned off). */
    void reset() {
        boolean was = !shown.isEmpty() || searching;
        shown.clear();
        unread.clear();
        searching = false;
        query = "";
        if (was) chat.refresh();
    }

    /** Each tick: a search ends when the chat closes. */
    void tick() {
        if (searching && !chat.open()) {
            searching = false;
            query = "";
            chat.refresh();
        }
    }

    // ------------------------------------------------------------------ the tab bar

    /*
     * The tabs sit at the right end of the line you type in, not over the chat: clients put the chat's
     * newest line in different places (on Lunar it's where a bar above the input would go), but the
     * input line is the same everywhere. They step aside while what's typed reaches them.
     */
    private static final int INPUT_TOP = 14, TEXT_X = 4;
    private static final boolean DEBUG = Boolean.getBoolean("prism.menu.debug");
    private int width;
    private String laidOut = "";

    /** One tab's place. */
    private static final class Spot {
        final String id, label;
        final int x, w;
        final boolean on, dot;

        Spot(String id, String label, int x, int w, boolean on, boolean dot) {
            this.id = id;
            this.label = label;
            this.x = x;
            this.w = w;
            this.on = on;
            this.dot = dot;
        }
    }

    private int top(int height) { return height - INPUT_TOP + 1; }

    /** Where each tab goes, right-aligned on the input line; empty while the typed text would run into them. */
    private java.util.List<Spot> layout(Draw d, int screenW) {
        java.util.List<String[]> want = new java.util.ArrayList<>();   // id, label, on, dot
        want.add(new String[] {ALL, ALL, String.valueOf(shown.isEmpty() && (tabs || !searching)), "false"});
        if (tabs) for (Kind k : Kind.TABS) want.add(new String[] {k.name(), k.label, String.valueOf(shown.contains(k)), String.valueOf(unread.contains(k))});
        if (search) want.add(new String[] {SEARCH, searching ? SEARCH + ": " + (query.isEmpty() ? "type..." : query) : SEARCH, String.valueOf(searching), "false"});
        int total = -GAP;
        int[] widths = new int[want.size()];
        for (int i = 0; i < widths.length; i++) total += (widths[i] = d.textWidth(want.get(i)[1]) + PAD * 2) + GAP;
        int x = screenW - 2 - total;
        java.util.List<Spot> out = new java.util.ArrayList<>();
        String typed = chat.input();
        if (typed != null && TEXT_X + d.textWidth(typed) + 6 > x) return out;   // the text needs the room
        for (int i = 0; i < widths.length; i++) {
            String[] t = want.get(i);
            out.add(new Spot(t[0], t[1], x, widths[i], Boolean.parseBoolean(t[2]), Boolean.parseBoolean(t[3])));
            x += widths[i] + GAP;
        }
        return out;
    }

    void draw(ChatScreenDrawEvent e, Draw d) {
        if (searching) {   // the search follows what's typed
            String typed = chat.input();
            String q = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
            if (!q.equals(query)) {
                query = q;
                chat.refresh();
            }
        }
        width = e.width();
        int y = top(e.height());
        StringBuilder where = DEBUG ? new StringBuilder() : null;
        for (Spot s : layout(d, e.width())) {
            d.rect(s.x, y, s.x + s.w, y + HEIGHT, s.on ? SHOWN_BG : HIDDEN_BG);
            if (s.on) d.rect(s.x, y + HEIGHT - 1, s.x + s.w, y + HEIGHT, 0xFFFFFFFF);
            d.text(s.label, s.x + PAD, y + 2, s.on ? 0xFFFFFFFF : 0xFFAAAAAA);
            if (s.dot) d.rect(s.x + s.w - 3, y + 1, s.x + s.w - 1, y + 3, DOT);
            if (where != null) where.append(' ').append(s.id.toUpperCase(Locale.ROOT)).append('=').append(s.x + s.w / 2).append(',').append(y + HEIGHT / 2);
        }
        if (where != null && !where.toString().equals(laidOut)) {   // tests: where to click
            laidOut = where.toString();
            System.out.println("PRISM CHAT TABS" + laidOut);
        }
    }

    void click(ChatScreenClickEvent e, Draw d, int height) {
        int y = top(height);
        if (e.y() < y || e.y() >= y + HEIGHT || e.button() != 0 || width == 0) return;
        Spot hit = null;
        for (Spot s : layout(d, width)) if (e.x() >= s.x && e.x() < s.x + s.w) hit = s;
        if (hit == null) return;
        e.cancel();
        if (ALL.equals(hit.id)) {
            shown.clear();
            unread.clear();
        } else if (SEARCH.equals(hit.id)) {
            searching = !searching;
            query = "";
        } else {
            Kind kind = Kind.valueOf(hit.id);
            if (!shown.remove(kind)) {
                shown.add(kind);
                unread.remove(kind);
            }
        }
        chat.refresh();
    }

    void key(ChatScreenKeyEvent e) {
        if (searching && e.key() == 28) e.cancel();   // Enter: nothing is sent while searching
    }
}
