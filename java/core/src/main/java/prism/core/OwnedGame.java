package prism.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

import prism.api.Draw;
import prism.api.Game;
import prism.api.Logger;
import prism.api.Subscription;
import prism.api.Visuals;
import prism.api.chat.ChatBox;

/**
 * One plugin's view of the game: the same game, but the chat filters, faces and visual changes it adds
 * are undone when it stops, and a failing one is turned off with the plugin's name in the log instead
 * of breaking chat for everyone.
 */
final class OwnedGame implements Game {
    private final Game game;
    private final Logger log;
    private final List<Subscription> subs = new ArrayList<>();
    private final Chat chat = new Chat();
    private final Looks looks = new Looks();
    private boolean closed;

    OwnedGame(Game game, Logger log) {
        this.game = game;
        this.log = log;
    }

    private volatile prism.api.game.Controls controls;

    /** Undoes everything this plugin added. */
    void close() {
        prism.core.game.ControlsImpl c = game instanceof GameImpl ? ((GameImpl) game).controlsImpl() : null;
        if (c != null) {
            try {
                c.release(this);
            } catch (RuntimeException e) {
                log.error("couldn't stop its controls", e);
            }
        }
        List<Subscription> all;
        synchronized (subs) {
            closed = true;
            all = new ArrayList<>(subs);
            subs.clear();
        }
        for (Subscription s : all) {
            try {
                s.cancel();
            } catch (RuntimeException e) {
                log.error("couldn't undo a chat or visual change", e);
            }
        }
    }

    private Subscription keep(Subscription s) {
        synchronized (subs) {
            if (closed) {
                s.cancel();
                return () -> { };
            }
            subs.add(s);
        }
        return () -> {
            synchronized (subs) {
                subs.remove(s);
            }
            s.cancel();
        };
    }

    /** Runs a plugin's callback; one that throws is logged and turned off, and {@code otherwise} is used. */
    private final class Guarded {
        final String what;
        volatile boolean off;

        Guarded(String what) { this.what = what; }

        <T> T run(java.util.function.Supplier<T> call, T otherwise) {
            if (off) return otherwise;
            try {
                return call.get();
            } catch (Throwable t) {
                off = true;
                log.error("its " + what + " failed and is turned off until it's enabled again", t);
                return otherwise;
            }
        }
    }

    private final class Chat implements ChatBox {
        private ChatBox box() {
            ChatBox b = game.chatBox();
            if (b == null) throw new IllegalStateException("no chat box in this game");
            return b;
        }

        @Override
        public Subscription filter(Predicate<String> visible) {
            if (visible == null) throw new IllegalArgumentException("visible");
            Guarded g = new Guarded("chat filter");
            return keep(box().filter(text -> g.run(() -> visible.test(text), true)));
        }

        @Override
        public Subscription heads(Function<String, String> sender) {
            if (sender == null) throw new IllegalArgumentException("sender");
            Guarded g = new Guarded("chat faces");
            return keep(box().heads(text -> g.run(() -> sender.apply(text), null)));
        }

        @Override public void refresh() { box().refresh(); }
        @Override public boolean headsAvailable() { return box().headsAvailable(); }
        @Override public boolean open() { return box().open(); }
        @Override public String input() { return box().input(); }
        @Override public float lineHeight() { return box().lineHeight(); }
    }

    private final class Looks implements Visuals {
        private Visuals v() {
            Visuals v = game.visuals();
            if (v == null) throw new IllegalStateException("no visuals in this game");
            return v;
        }

        @Override public Subscription hotbarSlide() { return keep(v().hotbarSlide()); }

        @Override
        public Subscription hitboxColors(Function<UUID, Integer> color) {
            if (color == null) throw new IllegalArgumentException("color");
            Guarded g = new Guarded("hitbox colours");
            return keep(v().hitboxColors(id -> g.run(() -> color.apply(id), null)));
        }

        @Override
        public Subscription actionBar(java.util.function.Supplier<String> text) {
            if (text == null) throw new IllegalArgumentException("text");
            Guarded g = new Guarded("action bar");
            return keep(v().actionBar(() -> g.run(text::get, null)));
        }
    }

    // ------------------------------------------------------------------ the rest is the game itself

    @Override public ChatBox chatBox() { return game.chatBox() == null ? null : chat; }
    @Override public Visuals visuals() { return game.visuals() == null ? null : looks; }

    @Override public String mappings() { return game.mappings(); }
    @Override public ClassLoader classLoader() { return game.classLoader(); }
    @Override public Class<?> gameClass(String mcp, String vanilla) throws ClassNotFoundException { return game.gameClass(mcp, vanilla); }
    @Override public String member(String mcp, String srg, String vanilla) { return game.member(mcp, srg, vanilla); }
    @Override public java.lang.reflect.Field field(Class<?> owner, String mcp, String srg, String vanilla) throws NoSuchFieldException {
        return game.field(owner, mcp, srg, vanilla);
    }
    @Override public java.lang.reflect.Method method(Class<?> owner, String mcp, String srg, String vanilla, Class<?>... params)
            throws NoSuchMethodException {
        return game.method(owner, mcp, srg, vanilla, params);
    }
    @Override public void chat(String message) { game.chat(message); }
    @Override public void chat(String message, String hover) { game.chat(message, hover); }
    @Override public void say(String message) { game.say(message); }
    @Override public void say(String message, String hover) { game.say(message, hover); }
    @Override public void chat(String message, String hover, prism.api.chat.Button... buttons) { game.chat(message, hover, buttons); }
    @Override public void say(String message, String hover, prism.api.chat.Button... buttons) { game.say(message, hover, buttons); }
    @Override public String name(String player) { return game.name(player); }
    @Override public void sendChat(String message) { game.sendChat(message); }
    @Override public Draw draw() { return game.draw(); }
    @Override public prism.api.game.LocalPlayer player() { return game.player(); }
    @Override public prism.api.game.World world() { return game.world(); }
    @Override public List<prism.api.game.TabEntry> tabList() { return game.tabList(); }
    @Override public prism.api.game.Sidebar sidebar() { return game.sidebar(); }
    @Override public prism.api.game.TabEntry tabEntry(String name) { return game.tabEntry(name); }
    @Override public java.util.Map<String, Integer> belowNames() { return game.belowNames(); }
    @Override public prism.api.screen.Container container() { return game.container(); }

    @Override
    public prism.api.game.Controls controls() {
        prism.api.game.Controls mine = controls;
        if (mine != null) return mine;
        prism.core.game.ControlsImpl c = game instanceof GameImpl ? ((GameImpl) game).controlsImpl() : null;
        if (c == null) return null;
        synchronized (subs) {
            if (closed) return null;
            if (controls == null) controls = c.forOwner(this);
            return controls;
        }
    }
}
