package prism.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.ToDoubleFunction;

import prism.api.Logger;
import prism.api.tab.TabColumn;
import prism.api.tab.TabList;
import prism.core.game.TabRenderer;

/**
 * Plugins' tab list columns and sort, which {@link TabRenderer} draws. Each plugin gets an
 * {@link Owned} view; closing it (the plugin stops) takes its columns and sort away.
 */
final class TabService implements TabRenderer.Model {
    private final List<Col> columns = new CopyOnWriteArrayList<>();
    /** Plugins' name labels, in the order plugins first set one. */
    private final List<Owned> labellers = new CopyOnWriteArrayList<>();
    /** Plugins with footer lines, in the order they first set them. */
    private final List<Owned> footers = new CopyOnWriteArrayList<>();
    /** Plugins hiding some of the server's footer lines. */
    private final List<Owned> hiders = new CopyOnWriteArrayList<>();
    /** Plugins hiding some of the server's header lines. */
    private final List<Owned> headHiders = new CopyOnWriteArrayList<>();
    /** Plugins' sorts, latest last; the latest one sorts, and removing it brings back the one before. */
    private final List<Sorter> sorters = new ArrayList<>();
    private volatile Sorter sorter;
    /** Plugins showing rows of their own, latest last; the latest one's show. */
    private final List<Owned> rowers = new CopyOnWriteArrayList<>();
    /** Who last set heads, ping and opacity (null: the game's look), and what they set. */
    private volatile Owned headsBy, pingBy, opacityBy;
    private volatile boolean headsShown = true, pingShown = true;
    private volatile int opacityPercent = 100;

    private void sortWith(Owned owner, ToDoubleFunction<UUID> score) {
        synchronized (sorters) {
            sorters.removeIf(s -> s.owner == owner);
            if (score != null) sorters.add(new Sorter(owner, score));
            sorter = sorters.isEmpty() ? null : sorters.get(sorters.size() - 1);
        }
    }
    private final Logger log;
    /** The columns {@link #headings()} returned this frame, for {@link #cell}. */
    private List<Col> shown = new ArrayList<>();

    TabService(Logger log) { this.log = log; }

    private static final class Sorter {
        final Owned owner;
        final ToDoubleFunction<UUID> score;

        Sorter(Owned owner, ToDoubleFunction<UUID> score) {
            this.owner = owner;
            this.score = score;
        }
    }

    final class Col implements TabColumn {
        final Owned owner;
        final String id, heading;
        final Map<UUID, String> cells = new ConcurrentHashMap<>();
        volatile boolean removed;

        Col(Owned owner, String id, String heading) {
            this.owner = owner;
            this.id = id;
            this.heading = heading;
        }

        @Override public String id() { return id; }
        @Override public String heading() { return heading; }

        @Override
        public void set(UUID player, String text) {
            if (player == null) throw new IllegalArgumentException("player is null");
            if (removed) return;
            if (text == null || text.isEmpty()) cells.remove(player);
            else cells.put(player, text.length() > 64 ? text.substring(0, 64) : text);
        }

        @Override public String get(UUID player) { return player == null ? null : cells.get(player); }
        @Override public void clear() { cells.clear(); }

        @Override
        public void remove() {
            removed = true;
            cells.clear();
            columns.remove(this);
        }
    }

    /** One plugin's columns. */
    final class Owned implements TabList {
        final String plugin;
        final Map<UUID, String> labels = new ConcurrentHashMap<>();
        final Map<UUID, Integer> colors = new ConcurrentHashMap<>();
        volatile String footer;
        volatile List<prism.api.tab.TabRow> rows;
        volatile java.util.function.Predicate<String> hide, hideHead;
        private volatile boolean closed;

        Owned(String plugin) { this.plugin = plugin; }

        @Override
        public synchronized TabColumn column(String id, String heading) {
            if (id == null || id.isEmpty()) throw new IllegalArgumentException("column id is empty");
            if (heading == null) heading = "";
            if (closed) throw new IllegalStateException(plugin + " is stopping");
            for (Col c : columns) if (c.owner == this && c.id.equals(id)) return c;
            Col c = new Col(this, id, heading.length() > 24 ? heading.substring(0, 24) : heading);
            columns.add(c);
            return c;
        }

        @Override
        public void sortBy(ToDoubleFunction<UUID> score) {
            if (!closed) sortWith(this, score);
        }

        @Override
        public void label(UUID player, String text) {
            if (player == null) throw new IllegalArgumentException("player is null");
            if (closed) return;
            if (text == null || text.isEmpty()) labels.remove(player);
            else {
                labels.put(player, text.length() > 48 ? text.substring(0, 48) : text);
                if (!labellers.contains(this)) labellers.add(this);
            }
        }

        @Override
        public void rowColor(UUID player, int argb) {
            if (player == null) throw new IllegalArgumentException("player is null");
            if (closed) return;
            if (argb == 0) colors.remove(player);
            else {
                colors.put(player, argb);
                if (!labellers.contains(this)) labellers.add(this);
            }
        }

        @Override
        public void footer(String text) {
            if (closed) return;
            if (text == null || text.isEmpty()) {
                footer = null;
                footers.remove(this);
            } else {
                footer = text.length() > 1000 ? text.substring(0, 1000) : text;
                if (!footers.contains(this)) footers.add(this);
            }
        }

        @Override
        public void hideFooterLines(java.util.function.Predicate<String> line) {
            if (closed) return;
            hide = line;
            if (line == null) hiders.remove(this);
            else if (!hiders.contains(this)) hiders.add(this);
        }

        @Override
        public void hideHeaderLines(java.util.function.Predicate<String> line) {
            if (closed) return;
            hideHead = line;
            if (line == null) headHiders.remove(this);
            else if (!headHiders.contains(this)) headHiders.add(this);
        }

        @Override
        public void heads(boolean shown) {
            if (closed) return;
            headsShown = shown;
            headsBy = this;
        }

        @Override
        public void ping(boolean shown) {
            if (closed) return;
            pingShown = shown;
            pingBy = this;
        }

        @Override
        public void opacity(int percent) {
            if (closed) return;
            opacityPercent = Math.max(0, Math.min(100, percent));
            opacityBy = this;
        }

        @Override
        public void rows(List<prism.api.tab.TabRow> list) {
            List<prism.api.tab.TabRow> copy = new ArrayList<>();
            if (list != null) for (prism.api.tab.TabRow r : list) if (r != null && copy.size() < 80) copy.add(r);
            synchronized (rowers) {
                if (closed) return;
                rowers.remove(this);
                rows = copy.isEmpty() ? null : copy;
                if (rows != null) rowers.add(this);
            }
        }

        void close() {
            synchronized (rowers) {
                closed = true;
                rowers.remove(this);
                rows = null;
            }
            if (headsBy == this) {
                headsBy = null;
                headsShown = true;
            }
            if (pingBy == this) {
                pingBy = null;
                pingShown = true;
            }
            if (opacityBy == this) {
                opacityBy = null;
                opacityPercent = 100;
            }
            hide = null;
            hiders.remove(this);
            hideHead = null;
            headHiders.remove(this);
            footer = null;
            footers.remove(this);
            labels.clear();
            colors.clear();
            labellers.remove(this);
            for (Col c : columns) if (c.owner == this) c.remove();
            sortWith(this, null);
        }
    }

    Owned owned(String plugin) { return new Owned(plugin); }

    // ------------------------------------------------------------------ the renderer's model

    @Override
    public List<String> headings() {
        List<Col> now = new ArrayList<>();
        List<String> out = new ArrayList<>();
        for (Col c : columns) {
            if (c.cells.isEmpty()) continue;
            now.add(c);
            out.add(c.heading);
        }
        shown = now;
        return out;
    }

    @Override
    public String label(UUID player) {
        String out = null;
        for (Owned o : labellers) {
            String l = o.labels.get(player);
            if (l != null) out = out == null ? l : out + l;
        }
        return out;
    }

    @Override
    public int rowColor(UUID player) {
        for (Owned o : labellers) {
            Integer c = o.colors.get(player);
            if (c != null) return c;
        }
        return 0;
    }

    @Override
    public List<String> footer() {
        List<String> out = new ArrayList<>();
        for (Owned o : footers) {
            String f = o.footer;
            if (f != null) out.addAll(java.util.Arrays.asList(f.split("\n")));
        }
        return out;
    }

    @Override
    public boolean hidingFooter() { return !hiders.isEmpty(); }

    @Override
    public boolean hideFooter(String plain) {
        for (Owned o : hiders) {
            java.util.function.Predicate<String> h = o.hide;
            try {
                if (h != null && h.test(plain)) return true;
            } catch (RuntimeException e) {
                o.hide = null;   // a broken rule stops hiding instead of breaking the tab list
            }
        }
        return false;
    }

    @Override
    public boolean hidingHeader() { return !headHiders.isEmpty(); }

    @Override
    public boolean hideHeader(String plain) {
        for (Owned o : headHiders) {
            java.util.function.Predicate<String> h = o.hideHead;
            try {
                if (h != null && h.test(plain)) return true;
            } catch (RuntimeException e) {
                o.hideHead = null;
            }
        }
        return false;
    }

    @Override
    public List<prism.api.tab.TabRow> rows() {
        List<prism.api.tab.TabRow> out = null;
        for (Owned o : rowers) {
            List<prism.api.tab.TabRow> r = o.rows;
            if (r != null) out = r;
        }
        return out;
    }

    @Override public boolean heads() { return headsShown; }
    @Override public boolean ping() { return pingShown; }
    @Override public int opacity() { return opacityPercent; }

    @Override
    public boolean labelled() {
        for (Owned o : labellers) if (!o.labels.isEmpty() || !o.colors.isEmpty()) return true;
        return false;
    }

    @Override
    public String cell(int col, UUID player) {
        List<Col> s = shown;
        return col < s.size() ? s.get(col).cells.get(player) : null;
    }

    private boolean sortFailed;

    @Override
    public double score(UUID player) {
        Sorter s = sorter;
        if (s == null) return Double.NaN;
        try {
            return s.score.applyAsDouble(player);
        } catch (Throwable t) {
            if (!sortFailed) {
                sortFailed = true;
                log.error(s.owner.plugin + "'s tab sort failed", t);
            }
            return Double.NaN;
        }
    }
}
