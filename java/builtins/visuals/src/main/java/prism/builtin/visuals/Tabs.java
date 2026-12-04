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
 * Chat tabs above the chat box while it's open: All, then Game, Party, Guild and DMs, any of which
 * can be picked together, and Search. A tab that's not shown gets a dot when a message for it comes.
 * Search filters the chat by what's typed (Enter doesn't send while searching).
 */
final class Tabs {
    static final int HEIGHT = 11, GAP = 2, PAD = 4;
    private static final int SHOWN_BG = 0xFF34343E, HIDDEN_BG = 0xF0101014;   // solid: the bar sits on the hotbar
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
        if (!shown.contains(k)) unread.add(k);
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

    private int top(int height) { return height - 27; }

    void draw(ChatScreenDrawEvent e, Draw d) {
        if (searching) {   // the search follows what's typed
            String typed = chat.input();
            String q = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
            if (!q.equals(query)) {
                query = q;
                chat.refresh();
            }
        }
        int y = top(e.height()), x = 2;
        x = tab(d, x, y, ALL, shown.isEmpty() && (tabs || !searching), false);
        if (tabs) for (Kind k : Kind.values()) x = tab(d, x, y, k.label, shown.contains(k), unread.contains(k));
        if (search) tab(d, x, y, searching ? SEARCH + ": " + (query.isEmpty() ? "type..." : query) : SEARCH, searching, false);
    }

    private int tab(Draw d, int x, int y, String label, boolean on, boolean dot) {
        int w = d.textWidth(label) + PAD * 2;
        d.rect(x, y, x + w, y + HEIGHT, on ? SHOWN_BG : HIDDEN_BG);
        if (on) d.rect(x, y + HEIGHT - 1, x + w, y + HEIGHT, 0xFFFFFFFF);
        d.text(label, x + PAD, y + 2, on ? 0xFFFFFFFF : 0xFFAAAAAA);
        if (dot) d.rect(x + w - 3, y + 1, x + w - 1, y + 3, DOT);
        return x + w + GAP;
    }

    void click(ChatScreenClickEvent e, Draw d, int height) {
        int y = top(height);
        if (e.y() < y || e.y() >= y + HEIGHT || e.button() != 0) return;
        int x = 2;
        String hit = null;
        Kind kind = null;
        int w = d.textWidth(ALL) + PAD * 2;
        if (e.x() >= x && e.x() < x + w) hit = ALL;
        x += w + GAP;
        if (tabs) {
            for (Kind k : Kind.values()) {
                w = d.textWidth(k.label) + PAD * 2;
                if (hit == null && e.x() >= x && e.x() < x + w) kind = k;
                x += w + GAP;
            }
        }
        if (search && hit == null && kind == null) {
            String label = searching ? SEARCH + ": " + (query.isEmpty() ? "type..." : query) : SEARCH;
            w = d.textWidth(label) + PAD * 2;
            if (e.x() >= x && e.x() < x + w) hit = SEARCH;
        }
        if (hit == null && kind == null) return;
        e.cancel();
        if (ALL.equals(hit)) {
            shown.clear();
            unread.clear();
        } else if (SEARCH.equals(hit)) {
            searching = !searching;
            query = "";
        } else if (!shown.remove(kind)) {
            shown.add(kind);
            unread.remove(kind);
            if (shown.size() == Kind.values().length) shown.clear();   // every kind: All
        }
        chat.refresh();
    }

    void key(ChatScreenKeyEvent e) {
        if (searching && e.key() == 28) e.cancel();   // Enter: nothing is sent while searching
    }
}
