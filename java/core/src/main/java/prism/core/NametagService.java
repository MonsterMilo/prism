package prism.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import prism.api.nametag.NametagLine;
import prism.api.nametag.Nametags;

/** Plugins' lines above name tags. Each plugin gets an {@link Owned} view; closing it takes its lines away. */
final class NametagService {
    private final List<Line> lines = new CopyOnWriteArrayList<>();

    final class Line implements NametagLine {
        final Owned owner;
        final String id;
        final Map<UUID, String> texts = new ConcurrentHashMap<>();
        volatile boolean removed;

        Line(Owned owner, String id) {
            this.owner = owner;
            this.id = id;
        }

        @Override public String id() { return id; }

        @Override
        public void set(UUID player, String text) {
            if (player == null) throw new IllegalArgumentException("player is null");
            if (removed) return;
            if (text == null || text.isEmpty()) texts.remove(player);
            else texts.put(player, text.length() > 96 ? text.substring(0, 96) : text);
        }

        @Override public String get(UUID player) { return player == null ? null : texts.get(player); }
        @Override public void clear() { texts.clear(); }

        @Override
        public void remove() {
            removed = true;
            texts.clear();
            lines.remove(this);
        }
    }

    /** One plugin's lines. */
    final class Owned implements Nametags {
        final String plugin;
        private volatile boolean closed;

        Owned(String plugin) { this.plugin = plugin; }

        @Override
        public synchronized NametagLine line(String id) {
            if (id == null || id.isEmpty()) throw new IllegalArgumentException("line id is empty");
            if (closed) throw new IllegalStateException(plugin + " is stopping");
            for (Line l : lines) if (l.owner == this && l.id.equals(id)) return l;
            Line l = new Line(this, id);
            lines.add(l);
            return l;
        }

        void close() {
            closed = true;
            for (Line l : lines) if (l.owner == this) l.remove();
        }
    }

    Owned owned(String plugin) { return new Owned(plugin); }

    /** What to draw above this player's name, bottom line first (empty: nothing). */
    List<String> above(UUID player) {
        List<String> out = null;
        for (Line l : lines) {
            String t = l.texts.get(player);
            if (t == null) continue;
            if (out == null) out = new ArrayList<>(2);
            out.add(t);
        }
        return out == null ? java.util.Collections.<String>emptyList() : out;
    }

    boolean any() {
        for (Line l : lines) if (!l.texts.isEmpty()) return true;
        return false;
    }
}
