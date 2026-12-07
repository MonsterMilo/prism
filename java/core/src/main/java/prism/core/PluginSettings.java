package prism.core;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import prism.api.Logger;
import prism.api.PluginInfo;
import prism.api.Subscription;
import prism.api.settings.ColumnOption;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.settings.SettingType;
import prism.api.settings.Settings;
import prism.core.config.ConfigFile;

/**
 * One plugin's settings. Values live in {@code config/<id>.json}; the layout (sections, types,
 * ranges) is written to {@code config/<id>.schema.json} so the desktop app can show and edit them
 * while the game isn't running. Edits made by the app are picked up by {@link #reloadIfChanged()}.
 */
final class PluginSettings implements Settings {
    private static final String KEY = "[A-Za-z0-9][A-Za-z0-9_-]*";

    private final PluginInfo info;
    private final Logger log;
    private final ConfigFile values, schema;
    /** Everything in the values file, including keys no setting claims (yet): never dropped. */
    private final Map<String, Object> stored = new LinkedHashMap<>();
    private final Map<String, SectionImpl> sections = new LinkedHashMap<>();
    private final Map<String, SettingImpl<?>> settings = new LinkedHashMap<>();

    /** Where the player's own sources ({@link Section#customSources}) get their {@code Source}s. */
    interface CustomHost {
        prism.api.source.Source custom(String url, String what);

        void forget(String url);
    }

    private volatile CustomHost customHost;

    /** Set once, before the plugin starts. */
    void customHost(CustomHost h) { customHost = h; }

    /** Source rows have no value. */
    private static final Codec<Void> NO_VALUE = new Codec<Void>() {
        Void decode(Object o) { return null; }
        Void normalize(Void v) { return null; }
    };
    private volatile boolean dirty, schemaDirty, closed;
    /** Keys changed here and not written yet: an outside edit of the file doesn't undo them. */
    private final Set<String> unsaved = new HashSet<>();

    PluginSettings(PluginInfo info, Path configDir, Logger log) {
        this(info, configDir, log, info.id());
    }

    /** {@code fileBase}: the files are {@code <fileBase>.json} and {@code <fileBase>.schema.json}. */
    PluginSettings(PluginInfo info, Path configDir, Logger log, String fileBase) {
        this.info = info;
        this.log = log;
        this.values = new ConfigFile(configDir.resolve(fileBase + ".json"));
        this.schema = new ConfigFile(configDir.resolve(fileBase + ".schema.json"));
        try {
            stored.putAll(values.read());
        } catch (IOException e) {
            log.warn("settings: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ Settings

    @Override
    public synchronized Section section(String key, String label) {
        check(key, "section key");
        SectionImpl s = sections.get(key);
        if (s != null && !s.columns.isEmpty()) throw new IllegalStateException("the section '" + key + "' is Prism's alert table");
        if (s == null) {
            s = new SectionImpl(key, label == null ? key : label);
            sections.put(key, s);
            schemaDirty = true;
        }
        return s;
    }

    /**
     * A section shown as a table of toggles with these columns (the alert routes). A section the
     * plugin made itself under this key is refused.
     */
    synchronized Section grid(String key, String label, List<String> columns) {
        check(key, "section key");
        SectionImpl s = sections.get(key);
        if (s != null && s.columns.isEmpty()) throw new IllegalStateException("the section '" + key + "' is used by the plugin itself");
        if (s == null) {
            s = new SectionImpl(key, label == null ? key : label);
            s.columns = Collections.unmodifiableList(new ArrayList<>(columns));
            sections.put(key, s);
            schemaDirty = true;
        }
        return s;
    }

    @Override
    public synchronized List<Section> sections() { return Collections.unmodifiableList(new ArrayList<Section>(sections.values())); }

    /** Each section's label with its settings, in order. */
    synchronized List<Map.Entry<String, List<SettingImpl<?>>>> bySection() {
        List<Map.Entry<String, List<SettingImpl<?>>>> out = new ArrayList<>();
        for (SectionImpl s : sections.values()) out.add(new java.util.AbstractMap.SimpleImmutableEntry<>(s.label, new ArrayList<>(s.items)));
        return out;
    }

    @Override
    public synchronized List<Setting<?>> all() { return Collections.unmodifiableList(new ArrayList<Setting<?>>(settings.values())); }

    @Override
    public synchronized Setting<?> get(String key) { return settings.get(key); }

    /** Every setting back to its default. Keys live on Sources and keys, not here, so they stay. */
    public void reset() {
        List<SettingImpl<?>> list;
        synchronized (this) {
            list = new ArrayList<>(settings.values());
        }
        for (SettingImpl<?> s : list) s.reset();
    }

    /** Adds a URL to a list of the player's own sources. Throws IllegalArgumentException with what's wrong. */
    @SuppressWarnings("unchecked")
    void addCustom(String key, String url) {
        SettingImpl<?> st = impl(key);
        if (st == null || st.type != SettingType.SOURCES) throw new IllegalArgumentException("no such list");
        List<String> v = new ArrayList<>((List<String>) st.get());
        String u = url == null ? "" : url.trim();
        if (v.contains(u)) throw new IllegalArgumentException("already added");
        v.add(u);
        ((SettingImpl<List<String>>) st).set(v);
    }

    /** For a source row the player added: takes its URL out of its list. Null for any other row. */
    @SuppressWarnings("unchecked")
    Runnable remover(String key) {
        SettingImpl<?> row = impl(key);
        if (row == null || row.removes == null) return null;
        String url = row.url, list = row.removes;
        return () -> {
            SettingImpl<?> st = impl(list);
            if (st == null) return;
            List<String> v = new ArrayList<>((List<String>) st.get());
            if (v.remove(url)) ((SettingImpl<List<String>>) st).set(v);
        };
    }

    SettingImpl<?> impl(String key) {
        synchronized (this) {
            return settings.get(key);
        }
    }

    /** TOP_LEFT -> "Top left". */
    static String readable(String name) {
        String s = name.replace('_', ' ').trim().toLowerCase(Locale.ROOT);
        return s.isEmpty() ? name : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ------------------------------------------------------------------ files

    /** Writes values and layout if they changed. Called about once a second and on disable. */
    void flush() {
        if (schemaDirty) {
            schemaDirty = false;
            try {
                schema.write(schemaJson());
            } catch (IOException e) {
                schemaDirty = true;   // try again next time (e.g. the file was locked for a moment)
                log.error("can't save settings layout", e);
            }
        }
        if (dirty) {
            dirty = false;
            Map<String, Object> copy;
            Set<String> keys;
            synchronized (this) {
                copy = new LinkedHashMap<>(stored);
                keys = new HashSet<>(unsaved);
            }
            try {
                if (values.writeIfUnchanged(copy)) {
                    synchronized (this) {
                        unsaved.removeAll(keys);
                    }
                } else {
                    dirty = true;   // the app wrote it meanwhile: merge its edit first (next scan)
                }
            } catch (IOException e) {
                dirty = true;
                log.error("can't save settings", e);
            }
        }
    }

    /** Applies edits someone else (the desktop app) made to the values file. */
    void reloadIfChanged() {
        Map<String, Object> fresh;
        try {
            fresh = values.readIfChanged();
        } catch (IOException e) {
            log.warn("settings: " + e.getMessage());
            return;
        }
        if (fresh == null) return;
        List<SettingImpl<?>> list;
        synchronized (this) {
            Map<String, Object> mine = new HashMap<>();
            for (String k : unsaved) mine.put(k, stored.get(k));
            stored.clear();
            stored.putAll(fresh);
            stored.putAll(mine);
            list = new ArrayList<>(settings.values());
        }
        for (SettingImpl<?> s : list) s.loadStored(true);
    }

    void close() {
        closed = true;
        flush();
        // listeners are the plugin's code: dropped so nothing keeps its class loader once it's gone
        List<SettingImpl<?>> list;
        synchronized (this) {
            list = new ArrayList<>(settings.values());
        }
        for (SettingImpl<?> s : list) s.listeners.clear();
    }

    private Map<String, Object> schemaJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", info.id());
        root.put("name", info.name());
        root.put("version", info.version());
        List<Object> secs = new ArrayList<>();
        synchronized (this) {
            for (SectionImpl sec : sections.values()) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("key", sec.key);
                s.put("label", sec.label);
                s.put("description", sec.description);
                if (!sec.columns.isEmpty()) s.put("columns", new ArrayList<Object>(sec.columns));
                if (sec.folded) s.put("folded", true);
                if (sec.layout != Section.Layout.LIST) s.put("layout", sec.layout.name().toLowerCase(Locale.ROOT));
                List<Object> items = new ArrayList<>();
                for (SettingImpl<?> st : sec.items) items.add(st.schema());
                s.put("settings", items);
                secs.add(s);
            }
        }
        root.put("sections", secs);
        return root;
    }

    private static void check(String key, String what) {
        if (key == null || !key.matches(KEY)) throw new IllegalArgumentException("bad " + what + " '" + key + "': use letters, digits, - or _");
    }

    static String colorString(int argb) { return String.format("#%08X", argb); }

    // ------------------------------------------------------------------ section

    private final class SectionImpl implements Section {
        final String key, label;
        volatile String description = "";
        volatile boolean folded;
        volatile Section.Layout layout = Section.Layout.LIST;
        /** Set before the section is published (under the settings lock); empty unless it's a table. */
        volatile List<String> columns = Collections.emptyList();
        final List<SettingImpl<?>> items = new CopyOnWriteArrayList<>();

        SectionImpl(String key, String label) {
            this.key = key;
            this.label = label;
        }

        @Override public String key() { return key; }
        @Override public String label() { return label; }
        @Override public String description() { return description; }
        @Override public List<String> columns() { return columns; }
        @Override public boolean folded() { return folded; }
        @Override public Section.Layout layout() { return layout; }

        @Override
        public Section layout(Section.Layout layout) {
            this.layout = layout == null ? Section.Layout.LIST : layout;
            schemaDirty = true;
            return this;
        }

        @Override
        public Section fold() {
            folded = true;
            schemaDirty = true;
            return this;
        }

        @Override
        public Section describe(String text) {
            description = text == null ? "" : text;
            schemaDirty = true;
            return this;
        }

        private <T> SettingImpl<T> add(String key, String label, SettingType type, T def, Codec<T> codec) {
            return add(key, label, type, def, codec, null);
        }

        /** {@code init} fills in range/options before anyone (the schema, the menu) can see the setting. */
        @SuppressWarnings("unchecked")
        private <T> SettingImpl<T> add(String key, String label, SettingType type, T def, Codec<T> codec,
                                       Consumer<SettingImpl<T>> init) {
            check(key, "setting key");
            String full = this.key + "." + key;
            synchronized (PluginSettings.this) {
                SettingImpl<?> existing = settings.get(full);
                if (existing != null) {
                    if (existing.type != type) throw new IllegalArgumentException(full + " already exists as a " + existing.type);
                    return (SettingImpl<T>) existing;
                }
                SettingImpl<T> s = new SettingImpl<>(full, label == null ? key : label, type, codec.normalize(def), codec);
                if (init != null) init.accept(s);
                settings.put(full, s);
                items.add(s);
                schemaDirty = true;
                s.loadStored(false);
                return s;
            }
        }

        @Override
        public Setting<Boolean> toggle(String key, String label, boolean def) {
            return add(key, label, SettingType.TOGGLE, def, new Codec<Boolean>() {
                Boolean decode(Object o) { return (Boolean) o; }
            });
        }

        @Override
        public Setting<Integer> slider(String key, String label, int def, int min, int max) {
            if (min > max) throw new IllegalArgumentException("min > max");
            return add(key, label, SettingType.SLIDER, def, new Codec<Integer>() {
                Integer decode(Object o) { return ((Number) o).intValue(); }
                Integer normalize(Integer v) { return Math.max(min, Math.min(max, v)); }
            }, s -> {
                s.min = min;
                s.max = max;
                s.step = 1;
            });
        }

        @Override
        public Setting<Double> slider(String key, String label, double def, double min, double max, double step) {
            if (!(min <= max) || !(step > 0)) throw new IllegalArgumentException("need min <= max and step > 0");
            int scale = Math.max(0, BigDecimal.valueOf(step).stripTrailingZeros().scale());
            return add(key, label, SettingType.SLIDER, def, new Codec<Double>() {
                Double decode(Object o) { return ((Number) o).doubleValue(); }
                Double normalize(Double v) {
                    if (v.isNaN()) throw new IllegalArgumentException("NaN");
                    double clamped = Math.max(min, Math.min(max, v));
                    double stepped = min + Math.round((clamped - min) / step) * step;
                    return BigDecimal.valueOf(Math.min(max, stepped)).setScale(scale, BigDecimal.ROUND_HALF_UP).doubleValue();
                }
            }, s -> {
                s.min = min;
                s.max = max;
                s.step = step;
                s.decimal = true;
            });
        }

        @Override
        public <E extends Enum<E>> Setting<E> choice(String key, String label, E def) {
            if (def == null) throw new IllegalArgumentException("default is null");
            Class<E> type = def.getDeclaringClass();
            E[] all = type.getEnumConstants();
            List<String> names = new ArrayList<>(), labels = new ArrayList<>();
            for (E e : all) {
                names.add(e.name());
                labels.add(e.toString().equals(e.name()) ? readable(e.name()) : e.toString());
            }
            return add(key, label, SettingType.CHOICE, def, new Codec<E>() {
                E decode(Object o) { return Enum.valueOf(type, (String) o); }
                Object encode(E v) { return v.name(); }
            }, s -> {
                s.options = Collections.unmodifiableList(names);
                s.labels = Collections.unmodifiableList(labels);
            });
        }

        @Override
        public Setting<String> choice(String key, String label, String def, String... options) {
            List<String> opts = Collections.unmodifiableList(new ArrayList<>(Arrays.asList(options)));
            if (opts.isEmpty() || !opts.contains(def)) throw new IllegalArgumentException("default must be one of the options");
            return add(key, label, SettingType.CHOICE, def, new Codec<String>() {
                String decode(Object o) { return (String) o; }
                String normalize(String v) {
                    if (!opts.contains(v)) throw new IllegalArgumentException("'" + v + "' isn't one of " + opts);
                    return v;
                }
            }, s -> {
                s.options = opts;
                s.labels = opts;
            });
        }

        @Override
        public Setting<String> text(String key, String label, String def) {
            return add(key, label, SettingType.TEXT, def == null ? "" : def, new Codec<String>() {
                String decode(Object o) { return (String) o; }
            });
        }

        @Override
        public Setting<Integer> key(String key, String label, int def) {
            return add(key, label, SettingType.KEY, def, new Codec<Integer>() {
                Integer decode(Object o) { return ((Number) o).intValue(); }
                Integer normalize(Integer v) {
                    if (v < 0 || v > 255) throw new IllegalArgumentException("key code " + v + " out of range");
                    return v;
                }
            });
        }

        @Override
        public Setting<Integer> color(String key, String label, int def) {
            return add(key, label, SettingType.COLOR, def, new Codec<Integer>() {
                Integer decode(Object o) {
                    if (o instanceof Number) return ((Number) o).intValue();
                    String s = ((String) o).trim();
                    if (s.startsWith("#")) s = s.substring(1);
                    if (s.length() == 6) s = "FF" + s;
                    if (s.length() != 8) throw new IllegalArgumentException("bad colour " + o);
                    return (int) Long.parseLong(s, 16);
                }
                Object encode(Integer v) { return colorString(v); }
            });
        }

        @Override
        public Setting<Void> button(String key, String label, Runnable action) {
            if (action == null) throw new IllegalArgumentException("action is null");
            return add(key, label, SettingType.BUTTON, null, new Codec<Void>() {
                Void decode(Object o) { return null; }
                Void normalize(Void v) { return null; }
            }, s -> s.action = action);
        }

        @Override
        public Setting<Void> source(prism.api.source.Source source) {
            if (source == null) throw new IllegalArgumentException("source is null");
            return add("source-" + source.id(), source.label(), SettingType.SOURCE, null, NO_VALUE, s -> s.source = source.id());
        }

        @Override
        public Setting<List<String>> customSources(String key, String label, String what, String... placeholders) {
            List<String> marks = Collections.unmodifiableList(new ArrayList<>(Arrays.asList(placeholders)));
            SettingImpl<List<String>> list = add(key, label, SettingType.SOURCES, Collections.<String>emptyList(), new Codec<List<String>>() {
                List<String> decode(Object o) {
                    List<String> out = new ArrayList<>();
                    for (Object x : (List<?>) o) out.add((String) x);
                    return out;
                }
                List<String> normalize(List<String> v) {
                    if (v == null) throw new IllegalArgumentException("value is null");
                    List<String> out = new ArrayList<>();
                    for (String x : v) {
                        String url = x == null ? "" : x.trim();
                        SourceService.CustomUrl.of(url);   // throws with what's wrong
                        boolean asks = marks.isEmpty();
                        for (String m : marks) asks |= url.contains(m);
                        if (!asks) throw new IllegalArgumentException("the URL needs " + String.join(" or ", marks) + " in it");
                        if (!out.contains(url)) out.add(url);
                    }
                    if (out.size() > MAX_CUSTOM) throw new IllegalArgumentException("at most " + MAX_CUSTOM + " of your own sources");
                    return Collections.unmodifiableList(out);
                }
                Object encode(List<String> v) { return new ArrayList<Object>(v); }
            }, s -> {
                s.options = marks;
                s.what = what == null ? "" : what;
                s.section = this;
                s.max = MAX_CUSTOM;
            });
            syncCustom(list);
            return list;
        }

        @Override
        public Setting<List<String>> picks(String key, String label, int max, List<String> defaults, String... options) {
            return list(key, label, SettingType.PICKS, max, defaults, Arrays.asList(options), Collections.emptyList(), false);
        }

        @Override
        public Setting<List<String>> livePicks(String key, String label, int max) {
            return list(key, label, SettingType.PICKS, max, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), true);
        }

        @Override
        public Setting<List<String>> columns(String key, String label, int max, List<String> defaults, List<ColumnOption> options) {
            if (options == null) throw new IllegalArgumentException("options is null");
            List<String> names = new ArrayList<>();
            for (ColumnOption o : options) names.add(o.label());
            return list(key, label, SettingType.COLUMNS, max, defaults, names, new ArrayList<>(options), false);
        }

        /** Picks and columns: up to {@code max} of the options, in order. */
        private Setting<List<String>> list(String key, String label, SettingType type, int max, List<String> defaults,
                                           List<String> options, List<ColumnOption> cols, boolean open) {
            List<String> opts = Collections.unmodifiableList(new ArrayList<>(options));
            if ((opts.isEmpty() && !open) || max < 1) throw new IllegalArgumentException("need options and max >= 1");
            if (new java.util.HashSet<>(opts).size() != opts.size()) throw new IllegalArgumentException("options repeat");
            if (defaults == null) throw new IllegalArgumentException("defaults is null");
            List<ColumnOption> colList = Collections.unmodifiableList(cols);
            return add(key, label, type, defaults, new Codec<List<String>>() {
                List<String> decode(Object o) {
                    List<String> out = new ArrayList<>();
                    for (Object x : (List<?>) o) out.add((String) x);
                    return out;
                }
                List<String> normalize(List<String> v) {
                    if (v == null) throw new IllegalArgumentException("value is null");
                    List<String> out = new ArrayList<>();
                    for (String x : v) {
                        if (open) {   // live picks: any short name, once (whatever its case)
                            String t = x == null ? "" : x.trim();
                            if (t.isEmpty() || t.length() > MAX_LIVE_PICK) throw new IllegalArgumentException("a pick is 1 to " + MAX_LIVE_PICK + " characters");
                            boolean seen = false;
                            for (String o : out) seen |= o.equalsIgnoreCase(t);
                            if (!seen && out.size() < max) out.add(t);
                            continue;
                        }
                        if (!opts.contains(x)) throw new IllegalArgumentException("'" + x + "' isn't one of " + opts);
                        if (!out.contains(x) && out.size() < max) out.add(x);
                    }
                    return Collections.unmodifiableList(out);
                }
                Object encode(List<String> v) { return new ArrayList<Object>(v); }
            }, s -> {
                s.options = opts;
                s.labels = opts;
                s.max = max;
                s.columns = colList;
                s.open = open;
            });
        }
    }

    private static final int MAX_CUSTOM = 10;
    private static final int MAX_LIVE_PICK = 40;

    /**
     * The source rows under a list of the player's own sources: one per URL, right after the list,
     * in its order. Rows for URLs taken out go (and their sources, once no plugin uses them).
     */
    @SuppressWarnings("unchecked")
    private void syncCustom(SettingImpl<?> listRow) {
        CustomHost host = customHost;
        SectionImpl sec = listRow.section;
        if (host == null || sec == null) return;
        List<String> urls;
        List<String> gone = new ArrayList<>();
        synchronized (this) {
            urls = (List<String>) listRow.value;
            for (SettingImpl<?> r : new ArrayList<>(listRow.rows)) {
                if (urls.contains(r.url)) continue;
                listRow.rows.remove(r);
                sec.items.remove(r);
                settings.remove(r.key);
                gone.add(r.url);
            }
            for (String url : urls) {
                boolean have = false;
                for (SettingImpl<?> r : listRow.rows) have |= r.url.equals(url);
                if (have) continue;
                prism.api.source.Source src;
                try {
                    src = host.custom(url, listRow.what);
                } catch (RuntimeException e) {
                    log.warn("your source " + url + ": " + e.getMessage());
                    continue;
                }
                SettingImpl<Void> r = new SettingImpl<>(sec.key + ".source-" + src.id(), src.label(), SettingType.SOURCE, null, NO_VALUE);
                r.source = src.id();
                r.url = url;
                r.removes = listRow.key;
                if (settings.containsKey(r.key)) continue;
                settings.put(r.key, r);
                listRow.rows.add(r);
            }
            // in the list's order, right after it
            List<SettingImpl<?>> ordered = new ArrayList<>();
            for (String url : urls) for (SettingImpl<?> r : listRow.rows) if (r.url.equals(url)) ordered.add(r);
            sec.items.removeAll(listRow.rows);
            int at = sec.items.indexOf(listRow);
            if (at >= 0) sec.items.addAll(at + 1, ordered);
            schemaDirty = true;
        }
        for (String url : gone) host.forget(url);
    }

    // ------------------------------------------------------------------ setting

    /** How a value type is stored and checked. */
    private abstract static class Codec<T> {
        abstract T decode(Object json);

        Object encode(T value) { return value; }

        T normalize(T value) {
            if (value == null) throw new IllegalArgumentException("value is null");
            return value;
        }
    }

    final class SettingImpl<T> implements Setting<T> {
        final String key;
        final String label;
        final SettingType type;
        final T def;
        private final Codec<T> codec;
        private volatile T value;
        private volatile String description = "";
        private final List<Consumer<? super T>> listeners = new CopyOnWriteArrayList<>();
        // set once by add()'s init, before the setting is published (under the settings lock)
        volatile double min, max, step;
        volatile boolean decimal;
        volatile List<String> options = Collections.emptyList(), labels = Collections.emptyList();
        /** A source row: the source's id. */
        volatile String source;
        /** A list of the player's own sources: what they're for, its section and its source rows. */
        volatile String what = "";
        volatile SectionImpl section;
        final List<SettingImpl<?>> rows = new CopyOnWriteArrayList<>();
        /** A source row the player added: its URL, and the key of the list it's in (its Remove button takes it out). */
        volatile String url, removes;
        volatile List<ColumnOption> columns = Collections.emptyList();
        /** Live picks: options the plugin changes ({@link #live}), shown with whatever is picked. */
        volatile boolean open;
        volatile List<String> live = Collections.emptyList();
        volatile Runnable action;
        /** What it {@link #needs}: a toggle of this plugin, or a source (null if nothing). */
        private volatile SettingImpl<?> parent;
        private volatile prism.api.source.Source needSource;

        SettingImpl(String key, String label, SettingType type, T def, Codec<T> codec) {
            this.key = key;
            this.label = label;
            this.type = type;
            this.def = def;
            this.codec = codec;
            this.value = def;
        }

        @Override public String key() { return key; }
        @Override public String label() { return label; }
        @Override public String description() { return description; }
        @Override public SettingType type() { return type; }
        @Override public T get() { return value; }
        @Override public T defaultValue() { return def; }
        @Override public double min() { return min; }
        @Override public double max() { return max; }
        @Override public double step() { return step; }
        @Override public List<String> options() { return options; }
        @Override public List<String> optionLabels() { return labels; }
        @Override public List<ColumnOption> columnOptions() { return columns; }

        @Override
        public Setting<T> describe(String text) {
            description = text == null ? "" : text;
            schemaDirty = true;
            return this;
        }

        private PluginSettings owner() { return PluginSettings.this; }

        @Override
        public Setting<T> needs(Setting<Boolean> on) {
            if (!(on instanceof SettingImpl) || ((SettingImpl<?>) on).owner() != PluginSettings.this || ((SettingImpl<?>) on).type != SettingType.TOGGLE) {
                throw new IllegalArgumentException("needs() takes a toggle of the same plugin");
            }
            for (SettingImpl<?> p = (SettingImpl<?>) on; p != null; p = p.parent) {
                if (p == this) throw new IllegalArgumentException("needs() would go round in a circle");
            }
            parent = (SettingImpl<?>) on;
            schemaDirty = true;
            return this;
        }

        @Override
        public Setting<T> needs(prism.api.source.Source source) {
            needSource = source;
            schemaDirty = true;
            return this;
        }

        @Override
        public boolean active() {
            prism.api.source.Source src = needSource;
            if (src != null && !src.enabled()) return false;
            SettingImpl<?> p = parent;
            return p == null || (Boolean.TRUE.equals(p.value) && p.active());
        }

        @Override
        public void set(T newValue) {
            if (type.valueless()) throw new UnsupportedOperationException(type.name().toLowerCase(Locale.ROOT) + " settings have no value");
            T v = codec.normalize(newValue);
            synchronized (PluginSettings.this) {
                if (v.equals(value)) return;
                value = v;
                stored.put(key, codec.encode(v));
                unsaved.add(key);
                dirty = true;
            }
            if (type == SettingType.SOURCES) syncCustom(this);
            if (open) syncOptions();
            fire(v);
        }

        @Override
        public Setting<T> options(List<String> options) {
            if (!open) throw new UnsupportedOperationException("only live picks have options to change");
            List<String> l = new ArrayList<>();
            if (options != null) for (String o : options) if (o != null && !o.trim().isEmpty() && o.trim().length() <= MAX_LIVE_PICK) l.add(o.trim());
            live = Collections.unmodifiableList(l);
            syncOptions();
            return this;
        }

        /** Live picks: the options shown are the plugin's, then whatever is picked that isn't one of them. */
        @SuppressWarnings("unchecked")
        private void syncOptions() {
            List<String> out = new ArrayList<>();
            List<String> both = new ArrayList<>(live);
            if (value instanceof List) both.addAll((List<String>) value);
            for (String o : both) {
                boolean seen = false;
                for (String x : out) seen |= x.equalsIgnoreCase(o);
                if (!seen) out.add(o);
            }
            List<String> now = Collections.unmodifiableList(out);
            synchronized (PluginSettings.this) {
                if (now.equals(options)) return;
                options = now;
                labels = now;
                schemaDirty = true;
            }
        }

        @Override
        public void reset() {
            if (!type.valueless()) set(def);
        }

        /** Sets the value from a string typed by the player (commands): "true", "0.5", "#FF00FF00", a choice... */
        void setFromText(String text) {
            Object json;
            switch (type) {
                case TOGGLE:
                    if (!text.equalsIgnoreCase("true") && !text.equalsIgnoreCase("false")
                            && !text.equalsIgnoreCase("on") && !text.equalsIgnoreCase("off")) {
                        throw new IllegalArgumentException("use on or off");
                    }
                    json = text.equalsIgnoreCase("true") || text.equalsIgnoreCase("on");
                    break;
                case SLIDER: case KEY:
                    try {
                        json = Double.parseDouble(text);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("'" + text + "' isn't a number");
                    }
                    break;
                case SOURCES: {
                    List<Object> urls = new ArrayList<>();
                    for (String part : text.trim().split("\\s+")) if (!part.isEmpty()) urls.add(part);
                    json = urls;
                    break;
                }
                case PICKS: case COLUMNS: {
                    List<Object> picked = new ArrayList<>();
                    for (String part : text.split(",")) {
                        String t = part.trim(), match = null;
                        if (t.isEmpty()) continue;
                        for (String o : options) if (o.equalsIgnoreCase(t)) match = o;
                        if (match == null && open) match = t;
                        if (match == null) throw new IllegalArgumentException("pick from " + options);
                        picked.add(match);
                    }
                    json = picked;
                    break;
                }
                case CHOICE: {
                    String match = null;
                    for (int i = 0; i < options.size(); i++) {
                        if (options.get(i).equalsIgnoreCase(text) || labels.get(i).equalsIgnoreCase(text)) match = options.get(i);
                    }
                    if (match == null) throw new IllegalArgumentException("choose one of " + labels);
                    json = match;
                    break;
                }
                default: json = text;
            }
            set(decodeChecked(json));
        }

        /** Takes the stored value (or the default if missing or invalid). */
        void loadStored(boolean notify) {
            if (type.valueless()) return;
            T v = def, old;
            synchronized (PluginSettings.this) {   // same lock as set(), so neither undoes the other
                Object raw = stored.get(key);
                if (raw != null) {
                    try {
                        v = decodeChecked(raw);
                    } catch (RuntimeException e) {
                        log.warn("setting " + key + ": ignoring saved value " + raw + " (" + e.getMessage() + ")");
                    }
                }
                old = value;
                value = v;
            }
            if (type == SettingType.SOURCES && section != null) syncCustom(this);
            if (open) syncOptions();
            if (notify && !v.equals(old)) fire(v);
        }

        private T decodeChecked(Object raw) {
            try {
                return codec.normalize(codec.decode(raw));
            } catch (ClassCastException e) {
                throw new IllegalArgumentException("wrong type");
            }
        }

        @SuppressWarnings("unchecked")
        String display() {
            if (type.valueless()) return "";
            if (type == SettingType.COLOR) return colorString((Integer) value);
            if (type == SettingType.CHOICE) {
                int i = options.indexOf(codec.encode(value).toString());
                return i >= 0 ? labels.get(i) : String.valueOf(value);
            }
            if (type == SettingType.PICKS || type == SettingType.COLUMNS || type == SettingType.SOURCES) {
                List<?> v = (List<?>) value;
                return v.isEmpty() ? "none" : String.join(", ", (List<String>) v);
            }
            return String.valueOf(value);
        }

        void press() {
            if (action == null) return;
            ClientThread.run(() -> {
                try {
                    action.run();
                } catch (Throwable t) {
                    log.error("button " + key + " failed", t);
                }
            });
        }

        @Override
        public Subscription onChange(Consumer<? super T> listener) {
            if (closed) throw new IllegalStateException("plugin is disabled");
            listeners.add(listener);
            return () -> listeners.remove(listener);
        }

        private void fire(T v) {
            if (listeners.isEmpty()) return;
            Runnable r = () -> {
                if (closed) return;
                for (Consumer<? super T> l : listeners) {
                    try {
                        l.accept(v);
                    } catch (Throwable t) {
                        log.error("setting " + key + " listener failed", t);
                    }
                }
            };
            if (ClientThread.isClientThread()) r.run();
            else ClientThread.run(r);
        }

        Map<String, Object> schema() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("type", type.name().toLowerCase(Locale.ROOT));
            m.put("label", label);
            m.put("description", description);
            if (!type.valueless()) m.put("default", codec.encode(def));
            if (type == SettingType.SOURCE) m.put("source", source);
            if (removes != null) {
                m.put("removes", removes);
                m.put("url", url);
            }
            if (type == SettingType.SOURCES) {
                m.put("placeholders", new ArrayList<Object>(options));
                m.put("max", (long) max);
            }
            if (parent != null) m.put("needs", parent.key);
            if (needSource != null) m.put("needsSource", needSource.id());
            if (type == SettingType.SLIDER) {
                m.put("min", decimal ? (Object) min : (Object) (long) min);
                m.put("max", decimal ? (Object) max : (Object) (long) max);
                m.put("step", decimal ? (Object) step : (Object) 1L);
                m.put("decimal", decimal);
            }
            if (type == SettingType.CHOICE || type == SettingType.PICKS || type == SettingType.COLUMNS) {
                m.put("options", new ArrayList<Object>(options));
                m.put("labels", new ArrayList<Object>(labels));
            }
            if (type == SettingType.PICKS || type == SettingType.COLUMNS) m.put("max", (long) max);
            if (type == SettingType.COLUMNS) {
                List<Object> cs = new ArrayList<>();
                for (ColumnOption o : columns) {
                    Map<String, Object> c = new LinkedHashMap<>();
                    c.put("heading", o.heading());
                    c.put("group", o.group());
                    c.put("samples", new ArrayList<Object>(o.samples()));
                    if (!o.warning().isEmpty()) c.put("warning", o.warning());
                    cs.add(c);
                }
                m.put("columns", cs);
            }
            return m;
        }
    }
}
