package prism.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.alert.Alert;
import prism.api.alert.AlertKind;
import prism.api.alert.Alerts;
import prism.api.alert.Route;
import prism.api.hud.Anchor;
import prism.api.hud.Canvas;
import prism.api.hud.HudPiece;
import prism.api.hud.Palette;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * Alerts for every plugin: each plugin declares kinds, the player picks per kind where they go
 * (a table in the plugin's settings), and this shows them: cards (one HUD piece for everyone),
 * chat lines, sounds and party chat.
 *
 * <p>Cards about the same player share one card while it's showing or waiting. Only so many show
 * at once; the rest wait, highest priority first, and their time starts when they show.
 */
final class AlertService {
    static final String SECTION = "alerts";
    private static final List<String> COLUMNS;
    static {
        List<String> c = new ArrayList<>();
        for (Route r : Route.values()) c.add(r.toString());
        COLUMNS = Collections.unmodifiableList(c);
    }
    private static final String KEY = "[A-Za-z0-9][A-Za-z0-9_-]*";
    private static final long SLIDE_MS = 180, FADE_MS = 300, SOUND_GAP_MS = 120, PARTY_GAP_MS = 1500;
    private static final int PARTY_QUEUE = 5;
    /** The game cuts a chat message at 100 characters; "/pc " takes 4. */
    static final int PARTY_MAX = 96;
    /** Logs each card as it shows (for the tests). */
    private static final boolean DEBUG = Boolean.getBoolean("prism.menu.debug");

    private final Supplier<String> style;
    private final Supplier<Integer> onScreen, seconds;
    /** A chat line: text, hover (null: none) and buttons after it. */
    interface ChatLine { void accept(String line, String hover, prism.api.chat.Button[] buttons); }

    private final ChatLine chat;
    /** A player's name in their colour (Game.name). */
    private volatile java.util.function.Function<String, String> name = n -> "§f" + n;
    private final Consumer<String> sendChat;
    private final Sounds sounds;
    private final Logger log;
    private final Tasks.Owned tasks;

    /** Showing first (oldest first), then waiting. Guarded by this. */
    private final List<Card> cards = new ArrayList<>();
    private final List<String> party = new ArrayList<>();
    private long lastSound, lastParty;
    private boolean partyScheduled;

    AlertService(Supplier<String> style, Supplier<Integer> onScreen, Supplier<Integer> seconds,
                 ChatLine chat, Consumer<String> sendChat, Sounds sounds, Logger log) {
        this.style = style;
        this.onScreen = onScreen;
        this.seconds = seconds;
        this.chat = chat;
        this.sendChat = sendChat;
        this.sounds = sounds;
        this.log = log;
        this.tasks = new Tasks.Owned(log);
    }

    void close() { tasks.close(); }

    /** One plugin's alerts; {@link Owned#close()} when it's disabled. */
    Owned owned(String owner, String ownerName, PluginSettings settings) { return new Owned(owner, ownerName, settings); }

    final class Owned implements Alerts {
        private final String owner, ownerName;
        private final PluginSettings settings;
        private final Map<String, Kind> kinds = new LinkedHashMap<>();
        private volatile boolean closed;

        Owned(String owner, String ownerName, PluginSettings settings) {
            this.owner = owner;
            this.ownerName = ownerName;
            this.settings = settings;
        }

        @Override
        public synchronized AlertKind kind(String id, String label, int color, Route... on) {
            if (closed) throw new IllegalStateException("plugin is disabled");
            if (id == null || !id.matches(KEY)) throw new IllegalArgumentException("bad alert id '" + id + "': use letters, digits, - or _");
            Kind k = kinds.get(id);
            if (k != null) return k;
            String name = label == null || label.isEmpty() ? id : label;
            Section table = settings.grid(SECTION, "Alerts", COLUMNS);
            if (table.description().isEmpty()) table.describe("Where each alert shows");
            Set<Route> defaults = EnumSet.noneOf(Route.class);
            if (on != null) for (Route r : on) if (r != null) defaults.add(r);
            List<Setting<Boolean>> toggles = new ArrayList<>();
            for (Route r : Route.values()) {
                toggles.add(table.toggle(id + "-" + r.name().toLowerCase(Locale.ROOT), name + ": " + r, defaults.contains(r)));
            }
            k = new Kind(this, id, name, color, toggles);
            kinds.put(id, k);
            return k;
        }

        void close() {
            closed = true;
            synchronized (AlertService.this) {
                for (Card c : cards) c.parts.removeIf(p -> p.kind != null && p.kind.owner == this);
                cards.removeIf(c -> c.parts.isEmpty());   // a card shared with another plugin keeps its parts
            }
        }
    }

    private final class Kind implements AlertKind {
        final Owned owner;
        final String id, label;
        volatile String tag;
        final int color;
        final List<Setting<Boolean>> toggles;
        volatile int priority;
        volatile String sound = "note.pling";
        volatile float pitch = 1f;

        Kind(Owned owner, String id, String label, int color, List<Setting<Boolean>> toggles) {
            this.owner = owner;
            this.id = id;
            this.label = label;
            this.tag = label;
            this.color = color | 0xFF000000;
            this.toggles = toggles;
        }

        @Override public String id() { return id; }
        @Override public String label() { return label; }

        @Override
        public AlertKind tag(String t) {
            tag = t == null ? "" : t.trim();
            return this;
        }
        @Override public int color() { return color; }
        @Override public boolean on(Route r) { return Boolean.TRUE.equals(toggles.get(r.ordinal()).get()); }

        @Override
        public AlertKind priority(int p) {
            priority = p;
            return this;
        }

        @Override
        public AlertKind sound(String name, float p) {
            if (name == null || name.isEmpty()) throw new IllegalArgumentException("no sound name");
            sound = name;
            pitch = p;
            return this;
        }

        @Override
        public Alert alert() { return new Builder(this); }
    }

    private final class Builder implements Alert {
        final Kind kind;
        String player, text = "", chatLine, partyText, hover;
        prism.api.chat.Button[] buttons;
        boolean partySet;
        long duration;
        boolean sent;

        Builder(Kind kind) { this.kind = kind; }

        @Override public Alert player(String name) { player = name == null || name.isEmpty() ? null : name; return this; }
        @Override public Alert text(String t) { text = t == null ? "" : t; return this; }
        @Override public Alert chat(String line) { chatLine = line; return this; }
        @Override public Alert hover(String t) { hover = t; return this; }
        @Override public Alert buttons(prism.api.chat.Button... b) { buttons = b == null ? null : b.clone(); return this; }
        @Override public Alert party(String message) { partyText = message; partySet = true; return this; }

        @Override
        public Alert duration(int millis) {
            duration = Math.max(1000, millis);
            return this;
        }

        @Override
        public void send() {
            if (sent) throw new IllegalStateException("already sent");
            sent = true;
            if (kind.owner.closed) return;
            deliver(this);
        }
    }

    // ------------------------------------------------------------------ routes

    private void deliver(Builder a) {
        Kind k = a.kind;
        if (k.on(Route.CARD)) card(k.owner.owner, k, a.player, a.text, a.duration);
        if (k.on(Route.CHAT)) {
            String line = a.chatLine != null ? a.chatLine
                    : prism.api.chat.Style.TAG + (a.player != null ? names(a.player) + " " : "") + "§7" + a.text;
            chat.accept(line, a.hover, a.buttons);
        }
        if (k.on(Route.SOUND)) sound(k.sound, k.pitch);
        if (k.on(Route.PARTY)) {
            String msg = a.partySet ? a.partyText
                    : a.player != null ? "[Prism] " + a.player + " " + a.text
                    : "[Prism] " + (k.tag.isEmpty() ? k.label : k.tag) + (a.text.isEmpty() ? "" : ": " + a.text);
            if (msg != null) party(strip(msg));
        }
    }

    private void sound(String name, float pitch) {
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (now - lastSound < SOUND_GAP_MS) return;   // a burst of alerts plays once
            lastSound = now;
        }
        sounds.play(name, pitch);
    }

    /** One message at a time, a little apart, so the server doesn't drop them for spam. */
    private void party(String msg) {
        if (msg.trim().isEmpty()) return;
        synchronized (this) {
            if (party.size() >= PARTY_QUEUE) return;
            party.add(cut(msg.trim(), PARTY_MAX));
            if (partyScheduled) return;
            partyScheduled = true;
        }
        sendNextParty();
    }

    private void sendNextParty() {
        String msg;
        long wait;
        synchronized (this) {
            if (party.isEmpty()) {
                partyScheduled = false;
                return;
            }
            wait = lastParty + PARTY_GAP_MS - System.currentTimeMillis();
            if (wait <= 0) {
                msg = party.remove(0);
                lastParty = System.currentTimeMillis();
                wait = PARTY_GAP_MS;
            } else {
                msg = null;
            }
        }
        if (msg != null) sendChat.accept("/pc " + msg);
        try {
            tasks.later(wait, this::sendNextParty);
        } catch (IllegalStateException stopping) {
            synchronized (this) {
                partyScheduled = false;
            }
        }
    }

    void names(java.util.function.Function<String, String> name) { this.name = name; }

    /** Each name of "Bob" or "Bob, Alice" in their colour. */
    private String names(String players) {
        StringBuilder sb = new StringBuilder();
        for (String p : players.split(", ")) sb.append(sb.length() == 0 ? "" : "§7, ").append(name.apply(p));
        return sb.toString();
    }

    /** Shows a sample alert on every route but party chat (the Test button). */
    void test() {
        card("prism", null, "Technoblade", "Test alert", 0);
        chat.accept(prism.api.chat.Style.TAG + names("Technoblade") + " §7Test alert", null, null);
        sound("note.pling", 1f);
    }

    // ------------------------------------------------------------------ cards

    private static final class Part {
        final Kind kind;   // null: the test card
        String text;

        Part(Kind kind, String text) {
            this.kind = kind;
            this.text = text;
        }

        int priority() { return kind == null ? 0 : kind.priority; }

        int color() { return kind == null ? 0xFFB37DFF : kind.color; }

        /** The colour for text: a little darker on light themes, so yellow and cyan stay readable. */
        int ink(Palette p) {
            int c = color();
            if (!p.light()) return c;
            int r = (c >> 16 & 255) * 70 / 100, g = (c >> 8 & 255) * 70 / 100, b = (c & 255) * 70 / 100;
            return 0xFF000000 | r << 16 | g << 8 | b;
        }

        /** The short word in front of the text: the kind's tag ("" draws none). */
        String label() { return kind == null ? "Alert" : kind.tag; }

        /** The title of a card with no player: the tag, else the table label. */
        String title() { return label().isEmpty() ? kind.label : label(); }

        /** The tag and a space, or nothing. */
        String lead() {
            String l = label();
            return l.isEmpty() ? "" : l + " ";
        }
    }

    private static final class Card {
        final String owner, player, key;
        final List<Part> parts = new ArrayList<>();
        final long born = System.currentTimeMillis();
        long duration, shown, expires;   // shown/expires 0 while waiting
        long touched = born;   // the last alert added to it

        Card(String owner, String player, String key) {
            this.owner = owner;
            this.player = player;
            this.key = key;
        }

        int priority() {
            int p = Integer.MIN_VALUE;
            for (Part part : parts) p = Math.max(p, part.priority());
            return p;
        }
    }

    private synchronized void card(String owner, Kind kind, String player, String text, long duration) {
        long now = System.currentTimeMillis();
        long ms = duration > 0 ? duration : seconds.get() * 1000L;
        String key = player != null ? player.toLowerCase(Locale.ROOT) : null;
        Card card = null;
        if (key != null) for (Card c : cards) if (key.equals(c.key)) card = c;
        if (card == null) {
            card = new Card(owner, player, key);
            cards.add(card);
        }
        Part part = null;
        for (Part p : card.parts) if (p.kind == kind) part = p;
        if (part == null) card.parts.add(new Part(kind, text));
        else part.text = text;
        card.parts.sort((a, b) -> Integer.compare(b.priority(), a.priority()));
        card.duration = Math.max(card.duration, ms);
        card.touched = now;
        if (card.shown != 0) card.expires = Math.max(card.expires, now + ms);
        promote(now);
    }

    /** At most this many cards wait; past it, the lowest priority (then oldest) goes. */
    static final int MAX_WAITING = 20;

    /**
     * Drops cards whose time is up and waiting ones gone stale (older than four times their time, at least
     * 45 s: they're about a lobby you've likely left), keeps the queue short, and shows waiting ones while there's room.
     */
    private void promote(long now) {
        int waiting = 0;
        for (Iterator<Card> it = cards.iterator(); it.hasNext(); ) {
            Card c = it.next();
            if (c.shown != 0 ? now >= c.expires : now - c.touched > Math.max(4 * c.duration, 45_000)) it.remove();
            else if (c.shown == 0) waiting++;
        }
        for (; waiting > MAX_WAITING; waiting--) {
            Card drop = null;
            for (Card c : cards) {
                if (c.shown != 0) continue;
                if (drop == null || c.priority() < drop.priority() || (c.priority() == drop.priority() && c.touched < drop.touched)) drop = c;
            }
            cards.remove(drop);
        }
        int max = Math.max(1, onScreen.get());
        while (true) {
            int showing = 0;
            Card next = null;
            for (Card c : cards) {
                if (c.shown != 0) showing++;
                else if (next == null || c.priority() > next.priority()) next = c;
            }
            if (showing >= max || next == null) return;
            next.shown = now;
            next.expires = now + next.duration;
            if (DEBUG) {
                StringBuilder parts = new StringBuilder();
                for (Part p : next.parts) parts.append(parts.length() == 0 ? "" : ", ").append(p.lead()).append(p.text);
                log.info("card shown: " + (next.player == null ? "-" : next.player) + " [" + parts + "]");
            }
        }
    }

    private synchronized List<Card> showing() {
        if (cards.isEmpty()) return java.util.Collections.emptyList();   // most frames
        promote(System.currentTimeMillis());
        List<Card> out = new ArrayList<>();
        for (Card c : cards) if (c.shown != 0) out.add(c);
        // oldest first: a new card joins the end, the others stay where they are
        out.sort((a, b) -> a.shown != b.shown ? Long.compare(a.shown, b.shown) : Long.compare(a.born, b.born));
        return out;
    }

    /** The "Alert cards" HUD piece. */
    HudPiece piece() {
        return new HudPiece() {
            @Override
            public float width(Canvas c, boolean example) {
                List<Card> list = example ? examples() : showing();
                float w = 0;
                for (Card card : list) w = Math.max(w, cardWidth(c, card));
                return w;
            }

            @Override
            public float height(Canvas c, boolean example) {
                List<Card> list = example ? examples() : showing();
                float h = 0;
                for (Card card : list) h += cardHeight(c, card) + GAP;
                return Math.max(0, h - GAP);
            }

            @Override
            public void draw(Canvas c, boolean example) {
                List<Card> list = example ? examples() : showing();
                float w = width(c, example), y = 0;
                long now = System.currentTimeMillis();
                for (Card card : list) {
                    float h = cardHeight(c, card);
                    float in = example ? 1 : Math.min(1, (now - card.shown) / (float) SLIDE_MS);
                    float out = example ? 1 : Math.min(1, (card.expires - now) / (float) FADE_MS);
                    float ease = 1 - (1 - in) * (1 - in);
                    c.alpha(Math.max(0, Math.min(ease, out)));
                    drawCard(c, card, (1 - ease) * 10, y, w, h, example ? 0.62f : (card.expires - now) / (float) card.duration);
                    c.alpha(1);
                    y += h + GAP;
                }
            }
        };
    }

    private static final float GAP = 3, PAD = 4, TITLE = 7, LINE = 6.2f, MIN_W = 96, MAX_W = 190;

    private boolean compact() { return "Compact".equals(style.get()); }

    /** Two sample cards for the HUD editor. */
    private List<Card> examples() {
        Card a = new Card("prism", "Technoblade", "a");
        a.parts.add(new Part(null, "Sample alert"));
        a.duration = 1;
        Card b = new Card("prism", null, null);
        b.parts.add(new Part(null, "Alerts without a player look like this"));
        b.duration = 1;
        List<Card> out = new ArrayList<>();
        out.add(a);
        out.add(b);
        return out;
    }

    private float cardWidth(Canvas c, Card card) {
        float w;
        if (compact()) {
            w = PAD * 2 + 3 + compactText(c, card, Float.MAX_VALUE).width;
        } else {
            w = card.player != null ? c.textWidth(card.player, TITLE, true) : 0;
            for (Part p : card.parts) {
                float lw = card.player == null && card.parts.size() == 1
                        ? Math.max(c.textWidth(p.title(), TITLE, true), c.textWidth(p.text, LINE, false))
                        : c.textWidth(p.lead(), LINE, true) + c.textWidth(p.text, LINE, false);
                w = Math.max(w, lw);
            }
            w += PAD * 2 + 3;
        }
        return Math.max(MIN_W, Math.min(MAX_W, w));
    }

    private float cardHeight(Canvas c, Card card) {
        if (compact()) return PAD * 2 - 1 + c.lineHeight(LINE) + 1;
        // a title (the player, or the kind's name when there's no player), then a line per part
        return PAD * 2 + 1.5f + c.lineHeight(TITLE) + 1.5f + card.parts.size() * (c.lineHeight(LINE) + 1);
    }

    private static final class Line {
        final List<String> texts = new ArrayList<>();
        final List<Integer> colors = new ArrayList<>();
        final List<Boolean> bold = new ArrayList<>();
        float width;
    }

    /** Compact: "Player  Nick is nicked · Cheat Scaffold" on one line, cut to fit {@code max}. */
    private Line compactText(Canvas c, Card card, float max) {
        Line l = new Line();
        Palette p = c.palette();
        if (card.player != null) add(c, l, card.player + "  ", p.text(), true, max);
        for (int i = 0; i < card.parts.size(); i++) {
            Part part = card.parts.get(i);
            if (i > 0) add(c, l, "  ", p.muted(), false, max);
            add(c, l, part.lead(), part.ink(p), true, max);
            add(c, l, part.text, p.muted(), false, max);
        }
        return l;
    }

    private static void add(Canvas c, Line l, String text, int color, boolean bold, float max) {
        if (text.isEmpty() || l.width >= max) return;
        float w = c.textWidth(text, LINE, bold);
        if (l.width + w > max) {
            text = c.fit(text, max - l.width, LINE, bold);
            w = c.textWidth(text, LINE, bold);
        }
        l.texts.add(text);
        l.colors.add(color);
        l.bold.add(bold);
        l.width += w;
    }

    private void drawCard(Canvas c, Card card, float x, float y, float w, float h, float left) {
        Palette p = c.palette();
        int stripe = card.parts.isEmpty() ? p.accent() : card.parts.get(0).color();
        c.shadow(x, y, w, h, 4, 5, p.shadow());
        c.round(x, y, w, h, 4, p.card());
        if (p.border() != 0) c.outline(x, y, w, h, 4, Math.max(c.pixel(), 0.5f), p.border());
        c.round(x + 2, y + 3, 1.5f, h - 7, 0.75f, stripe);
        float tx = x + PAD + 3, inner = w - PAD * 2 - 3;
        if (compact()) {
            Line l = compactText(c, card, inner);
            float lx = tx;
            for (int i = 0; i < l.texts.size(); i++) lx += c.text(l.texts.get(i), lx, y + PAD, LINE, l.colors.get(i), l.bold.get(i));
        } else {
            float ty = y + PAD;
            boolean titled = card.player != null || card.parts.size() > 1;
            if (titled) {
                c.text(c.fit(card.player != null ? card.player : "Alerts", inner, TITLE, true), tx, ty, TITLE, p.text(), true);
                ty += c.lineHeight(TITLE) + 1.5f;
                for (Part part : card.parts) {
                    float lw = part.lead().isEmpty() ? 0 : c.text(c.fit(part.lead(), inner, LINE, true), tx, ty, LINE, part.ink(p), true);
                    c.text(c.fit(part.text, inner - lw, LINE, false), tx + lw, ty, LINE, p.muted(), false);
                    ty += c.lineHeight(LINE) + 1;
                }
            } else {
                Part part = card.parts.get(0);
                c.text(c.fit(part.title(), inner, TITLE, true), tx, ty, TITLE, part.ink(p), true);
                ty += c.lineHeight(TITLE) + 1.5f;
                c.text(c.fit(part.text, inner, LINE, false), tx, ty, LINE, p.muted(), false);
            }
        }
        // time left, under the text
        float bx = tx, full = x + w - 4 - bx, bw = full * Math.max(0, Math.min(1, left));
        c.rect(bx, y + h - 2, full, 0.75f, p.faint());
        if (bw > 0) c.rect(bx, y + h - 2, bw, 0.75f, stripe);
    }

    // ------------------------------------------------------------------ text

    static String strip(String s) { return s.replaceAll("§.", ""); }

    /** {@code s} in at most {@code max} characters, cut at a space with "..." when it's longer. */
    static String cut(String s, int max) {
        if (s.length() <= max) return s;
        int end = s.lastIndexOf(' ', max - 3);
        if (end < max / 2) end = max - 3;
        return s.substring(0, end).trim() + "...";
    }

    static final Anchor ANCHOR = Anchor.TOP_RIGHT;
}
