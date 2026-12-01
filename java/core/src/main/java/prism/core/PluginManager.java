package prism.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import prism.api.Commands;
import prism.api.EventBus;
import prism.api.Game;
import prism.api.Logger;
import prism.api.Network;
import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.PluginInfo;
import prism.api.Scheduler;
import prism.api.event.PluginDisableEvent;
import prism.api.event.PluginEnableEvent;
import prism.api.settings.Settings;
import prism.core.config.ConfigFile;

/**
 * Loads every jar in the plugins folder and hot-reloads it when the file changes.
 * Each jar is copied to a cache file first, so the original stays unlocked and can be replaced
 * while the game runs. A changed file is reloaded once it has stopped changing for one scan.
 *
 * <p>The player can switch plugins off; the list is {@code config/prism.json} ("disabled"), which
 * the desktop app may also edit. Settings files are saved and re-read on the same once-a-second scan.
 */
final class PluginManager {
    private static final long SCAN_MS = 1000;

    /** What the player sees about one plugin jar. */
    static final class State {
        final String file;
        final PluginInfo info;       // null if the jar couldn't be read
        final boolean enabled;
        final String error;          // why it isn't running, or null
        final PluginSettings settings;   // null unless enabled

        State(String file, PluginInfo info, boolean enabled, String error, PluginSettings settings) {
            this.file = file;
            this.info = info;
            this.enabled = enabled;
            this.error = error;
            this.settings = settings;
        }

        String name() { return info == null ? file : info.name(); }
    }

    private final Path pluginsDir, cacheDir, dataDir, configDir, actionsDir;
    private final ClassLoader parent;
    private final Bus bus;
    private final Game game;
    private final Network network;
    private final CommandRegistry commands;
    private final ConfigFile prismConfig;
    private final Logger log = CoreLog.forSource("plugins");

    /** file name -> entry */
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    /** file name -> signature seen on the previous scan (to wait until a copy has finished) */
    private final Map<String, String> lastSeen = new HashMap<>();
    private final Set<String> disabled = new LinkedHashSet<>();
    private Map<String, Object> prismSettings = new LinkedHashMap<>();
    private Thread thread;
    private volatile boolean running;
    private int cacheCounter;
    private boolean firstScan = true;

    PluginManager(Path home, ClassLoader parent, Bus bus, Game game, Network network, CommandRegistry commands) {
        this.network = network;
        this.commands = commands;
        this.pluginsDir = home.resolve("plugins");
        this.cacheDir = home.resolve("cache").resolve("plugins");
        this.dataDir = home.resolve("data");
        this.configDir = home.resolve("config");
        this.actionsDir = configDir.resolve("actions");
        this.prismConfig = new ConfigFile(configDir.resolve("prism.json"));
        this.parent = parent;
        this.bus = bus;
        this.game = game;
    }

    void start() {
        try {
            Files.createDirectories(pluginsDir);
            Files.createDirectories(cacheDir);
            Files.createDirectories(actionsDir);
            clearDir(cacheDir);
            clearDir(actionsDir);   // presses from before this start are stale
        } catch (IOException e) {
            log.error("can't create plugin folders", e);
        }
        readPrismConfig(true);
        running = true;
        List<String> first = scan();
        if (!first.isEmpty()) game.chat("§d[Prism] §fLoaded " + String.join(", ", first));
        else game.chat("§d[Prism] §fLoaded");
        thread = new Thread(this::loop, "Prism Plugins");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(3000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (this) {
            List<Entry> list = new ArrayList<>(entries.values());
            for (int i = list.size() - 1; i >= 0; i--) disable(list.get(i));
            entries.clear();
        }
        clearDir(cacheDir);
    }

    /** Running plugins. */
    synchronized List<PluginInfo> plugins() {
        List<PluginInfo> out = new ArrayList<>();
        for (Entry e : entries.values()) if (e.loaded != null) out.add(e.info);
        return out;
    }

    /** Every plugin jar, running or not, sorted by name. */
    synchronized List<State> states() {
        List<State> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            out.add(new State(e.file, e.info, e.loaded != null, e.error, e.loaded == null ? null : e.loaded.ctx.settings));
        }
        out.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        return out;
    }

    /** Finds a plugin by id or name (any case). */
    synchronized State find(String idOrName) {
        for (State s : states()) {
            if (s.info != null && (s.info.id().equalsIgnoreCase(idOrName) || s.info.name().equalsIgnoreCase(idOrName))) return s;
        }
        return null;
    }

    /**
     * Switches a plugin on or off and remembers it. Returns what happened, for chat.
     * @throws IllegalArgumentException if there's no such plugin
     */
    synchronized String setEnabled(String idOrName, boolean on) {
        State s = find(idOrName);
        if (s == null) throw new IllegalArgumentException("no plugin called '" + idOrName + "'");
        String id = s.info.id();
        if (on ? !disabled.remove(id) : !disabled.add(id)) return s.name() + " is already " + (on ? "on" : "off");
        savePrismConfig();
        return applyDisabled();
    }

    private void loop() {
        while (running) {
            try {
                Thread.sleep(SCAN_MS);
            } catch (InterruptedException e) {
                return;
            }
            List<String> changed = new ArrayList<>();
            if (readPrismConfig(false)) {
                String applied;
                synchronized (this) {
                    applied = applyDisabled();
                }
                if (!applied.isEmpty()) changed.add(applied);
            }
            changed.addAll(scan());
            if (!changed.isEmpty()) game.chat("§d[Prism] §f" + String.join(", ", changed));
            syncSettings();
            runActions();
        }
    }

    // ------------------------------------------------------------------ prism.json

    /** Reads config/prism.json; returns true if the disabled list changed. */
    private boolean readPrismConfig(boolean first) {
        Map<String, Object> m;
        try {
            m = first ? prismConfig.read() : prismConfig.readIfChanged();
        } catch (IOException e) {
            log.warn(e.getMessage());
            return false;
        }
        if (m == null) return false;
        Set<String> now = new LinkedHashSet<>();
        Object list = m.get("disabled");
        if (list instanceof List) for (Object o : (List<?>) list) if (o instanceof String) now.add((String) o);
        synchronized (this) {
            prismSettings = m;
            if (now.equals(disabled)) return false;
            disabled.clear();
            disabled.addAll(now);
        }
        return true;
    }

    private void savePrismConfig() {
        Map<String, Object> m = new LinkedHashMap<>(prismSettings);
        m.put("disabled", new ArrayList<Object>(disabled));
        prismSettings = m;
        try {
            prismConfig.write(m);
        } catch (IOException e) {
            log.error("can't save prism.json", e);
        }
    }

    /** Starts or stops plugins to match the disabled list. Returns e.g. "Disabled Example". */
    private String applyDisabled() {
        List<String> done = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (e.info == null) continue;
            boolean want = !disabled.contains(e.info.id());
            if (want && e.loaded == null && e.error == null) {
                if (enable(e)) done.add("Enabled " + e.info.name());
            } else if (!want && e.loaded != null) {
                disable(e);
                done.add("Disabled " + e.info.name());
            }
        }
        return String.join(", ", done);
    }

    // ------------------------------------------------------------------ folder scan

    /** One pass over the folder. Returns what changed, e.g. "Loaded Example" or "Reloaded Example". */
    private synchronized List<String> scan() {
        List<String> done = new ArrayList<>();
        Map<String, String> now = new HashMap<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(pluginsDir, "*.jar")) {
            for (Path p : ds) {
                try {
                    now.put(p.getFileName().toString(), Files.size(p) + ":" + Files.getLastModifiedTime(p).toMillis());
                } catch (IOException ignored) {
                }
            }
        } catch (IOException e) {
            log.error("can't read plugins folder", e);
            return done;
        }
        for (String name : new ArrayList<>(entries.keySet())) {
            if (!now.containsKey(name)) {
                disable(entries.remove(name));
                log.info(name + " removed");
            }
        }
        List<String> names = new ArrayList<>(now.keySet());
        Collections.sort(names);
        for (String name : names) {
            String sig = now.get(name);
            Entry cur = entries.get(name);
            if (cur != null && cur.signature.equals(sig)) continue;
            boolean stable = firstScan || sig.equals(lastSeen.get(name));
            if (!stable) continue;   // still being written; look again next scan
            boolean reload = cur != null && cur.loaded != null;
            if (cur != null) disable(entries.remove(name));
            Entry e = open(name, sig);
            entries.put(name, e);
            if (e.info == null || disabled.contains(e.info.id())) continue;
            if (enable(e)) done.add(firstScan ? e.info.name() : (reload ? "Reloaded " : "Loaded ") + e.info.name());
        }
        lastSeen.clear();
        lastSeen.putAll(now);
        firstScan = false;
        return done;
    }

    /** Reads a jar's plugin.properties. Never throws: problems end up in Entry.error. */
    private Entry open(String file, String signature) {
        Entry e = new Entry(file, signature);
        try {
            e.info = readInfo(pluginsDir.resolve(file), file);
            for (Entry other : entries.values()) {
                if (other.info != null && other.info.id().equals(e.info.id())) {
                    throw new IOException("id '" + e.info.id() + "' already used by " + other.file);
                }
            }
        } catch (Throwable t) {
            e.error = t.getMessage();
            log.error("can't load " + file + ": " + t.getMessage());
            game.chat("§d[Prism] §c" + file + " failed to load (see log)");
        }
        return e;
    }

    private boolean enable(Entry e) {
        Path copy = cacheDir.resolve((cacheCounter++) + "-" + e.file);
        URLClassLoader cl = null;
        Loaded l = null;
        try {
            Files.copy(pluginsDir.resolve(e.file), copy, StandardCopyOption.REPLACE_EXISTING);
            cl = new URLClassLoader(new URL[] {copy.toUri().toURL()}, parent);
            Plugin plugin = (Plugin) Class.forName(e.info.main(), true, cl).getDeclaredConstructor().newInstance();
            l = new Loaded(e.info, plugin, cl, copy);
            plugin.onEnable(l.ctx);
            e.loaded = l;
            log.info("enabled " + e.info);
            bus.post(new PluginEnableEvent(e.info));
            return true;
        } catch (Throwable t) {
            log.error("failed to load " + e.file, t);
            e.error = "failed to start: " + t;
            game.chat("§d[Prism] §c" + e.file + " failed to load (see log)");
            if (l != null) l.ctx.close();   // drop whatever onEnable registered before failing
            closeQuietly(cl);
            deleteQuietly(copy);
            return false;
        }
    }

    private void disable(Entry e) {
        if (e == null || e.loaded == null) return;
        Loaded l = e.loaded;
        e.loaded = null;
        bus.post(new PluginDisableEvent(l.info));
        try {
            l.plugin.onDisable();
        } catch (Throwable t) {
            log.error(l.info.name() + " failed to disable", t);
        }
        l.ctx.close();
        closeQuietly(l.loader);
        deleteQuietly(l.copy);
        log.info("disabled " + l.info);
    }

    // ------------------------------------------------------------------ settings + app actions

    private void syncSettings() {
        List<PluginSettings> list = new ArrayList<>();
        synchronized (this) {
            for (Entry e : entries.values()) if (e.loaded != null) list.add(e.loaded.ctx.settings);
        }
        for (PluginSettings s : list) {
            s.reloadIfChanged();
            s.flush();
        }
    }

    /** Buttons pressed in the desktop app: files named {@code <pluginid>@<setting key>} in config/actions. */
    private void runActions() {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(actionsDir)) {
            for (Path p : ds) files.add(p);
        } catch (IOException e) {
            return;
        }
        for (Path p : files) {
            String name = p.getFileName().toString();
            deleteQuietly(p);
            int at = name.indexOf('@');
            if (at <= 0) continue;
            State s = find(name.substring(0, at));
            PluginSettings.SettingImpl<?> setting = s == null || s.settings == null ? null : s.settings.impl(name.substring(at + 1));
            if (setting != null) setting.press();
            else log.warn("button " + name + ": no such plugin or setting");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static PluginInfo readInfo(Path jar, String file) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry("plugin.properties");
            if (entry == null) throw new IOException(file + " has no plugin.properties");
            Properties p = new Properties();
            try (InputStream in = zip.getInputStream(entry)) {
                p.load(in);
            }
            String id = p.getProperty("id"), main = p.getProperty("main");
            if (id == null || main == null) throw new IOException(file + ": plugin.properties needs id and main");
            if (!id.matches("[a-z0-9][a-z0-9_-]*")) throw new IOException(file + ": id must be lowercase letters, digits, - or _");
            if (id.equals("prism")) throw new IOException(file + ": the id 'prism' is reserved");
            return new PluginInfo(id, p.getProperty("name", id), p.getProperty("version", "0"), main);
        } catch (java.util.zip.ZipException e) {
            throw new IOException(file + " is not a valid jar");
        }
    }

    private static void clearDir(Path dir) {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) deleteQuietly(p);
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(URLClassLoader cl) {
        if (cl == null) return;
        try {
            cl.close();
        } catch (IOException ignored) {
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // still locked on Windows; removed by clearDir() on the next start
        }
    }

    private static final class Entry {
        final String file, signature;
        PluginInfo info;
        Loaded loaded;
        String error;

        Entry(String file, String signature) {
            this.file = file;
            this.signature = signature;
        }
    }

    private final class Loaded {
        final PluginInfo info;
        final Plugin plugin;
        final URLClassLoader loader;
        final Path copy;
        final Context ctx;

        Loaded(PluginInfo info, Plugin plugin, URLClassLoader loader, Path copy) {
            this.info = info;
            this.plugin = plugin;
            this.loader = loader;
            this.copy = copy;
            this.ctx = new Context(info);
        }
    }

    private final class Context implements PluginContext {
        private final PluginInfo info;
        private final Logger log;
        private final Bus.Owned events;
        private final Tasks.Owned tasks;
        private final CommandRegistry.Owned cmds;
        final PluginSettings settings;

        Context(PluginInfo info) {
            this.info = info;
            this.log = CoreLog.forSource(info.id());
            this.events = bus.owned(info.id());
            this.tasks = new Tasks.Owned(log);
            this.cmds = commands.owned(info.id(), info.name());
            this.settings = new PluginSettings(info, configDir, log);
        }

        @Override public PluginInfo info() { return info; }
        @Override public Logger log() { return log; }
        @Override public EventBus events() { return events; }
        @Override public Scheduler scheduler() { return tasks; }
        @Override public Game game() { return game; }
        @Override public Network network() { return network; }
        @Override public Commands commands() { return cmds; }
        @Override public Settings settings() { return settings; }

        @Override
        public Path dataFolder() {
            Path p = dataDir.resolve(info.id());
            try {
                Files.createDirectories(p);
            } catch (IOException e) {
                log.error("can't create " + p, e);
            }
            return p;
        }

        void close() {
            events.close();
            tasks.close();
            cmds.close();
            settings.close();
        }
    }
}
