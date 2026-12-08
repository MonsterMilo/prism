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
 * while the game runs. Each game has its own cache folder ({@code cache/plugins/<pid>}), so two games
 * running Prism at once (say Lunar and vanilla) never fight over the same copy. A changed file is reloaded once it has stopped changing for one scan.
 *
 * <p>The player can switch plugins off; the list is {@code config/prism.json} ("disabled"), which
 * the desktop app may also edit. Settings files are saved and re-read on the same once-a-second scan.
 *
 * <p>Threads: every change (scan, on/off, unload) holds {@link #life} and runs plugin code on a Prism
 * thread, never the client thread. Readers ({@link #states()}, the menu every frame) only read
 * {@link #view}, a copy made after each change, so they never wait for a plugin's onEnable.
 */
final class PluginManager {
    private static final long SCAN_MS = 1000;
    /** File base (and app id) of Prism's own settings: {@code config/prism.settings.json}. Not a valid plugin id. */
    static final String CORE_SETTINGS = "prism.settings";

    /** What the player sees about one plugin jar. */
    static final class State {
        final String file;
        final PluginInfo info;       // null if the jar couldn't be read
        final boolean enabled;
        final String error;          // why it isn't running, or null
        final PluginSettings settings;   // null unless enabled
        /** Shipped inside Prism (a category like Stats): can be switched off, not removed. */
        final boolean builtin;
        /** The plugin's own icon (icon=<file>.png), or null for a named or the default icon. */
        final java.awt.image.BufferedImage iconImage;

        State(String file, PluginInfo info, boolean enabled, String error, PluginSettings settings, boolean builtin) {
            this(file, info, enabled, error, settings, builtin, null);
        }

        State(String file, PluginInfo info, boolean enabled, String error, PluginSettings settings, boolean builtin,
              java.awt.image.BufferedImage iconImage) {
            this.iconImage = iconImage;
            this.file = file;
            this.info = info;
            this.enabled = enabled;
            this.error = error;
            this.settings = settings;
            this.builtin = builtin;
        }

        String name() { return info == null ? file : info.name(); }
    }

    private final Path pluginsDir, cacheRoot, cacheDir, dataDir, configDir, actionsDir;
    private final ClassLoader parent;
    private final Bus bus;
    private final Game game;
    private final Network network;
    private final CommandRegistry commands;
    private final ConfigFile prismConfig;
    private final Logger log = CoreLog.forSource("plugins");

    /** Held while plugins are scanned, started or stopped; guards everything below up to {@link #view}. */
    private final Object life = new Object();
    /** file name -> entry */
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    /** file name -> signature seen on the previous scan (to wait until a copy has finished) */
    private final Map<String, String> lastSeen = new HashMap<>();
    private final Set<String> disabled = new LinkedHashSet<>();
    /**
     * Plugins (by id) the player turned on themselves although they aren't from the Prism catalog
     * (prism.json "trusted"), and those off for now because of it ("untrusted", which the app shows).
     */
    private final Set<String> trusted = new LinkedHashSet<>(), untrusted = new LinkedHashSet<>();
    /** config/plugin-trust.txt: the SHA-256 of each jar installed from the catalog (the app writes it too). */
    private final Path trustFile;
    /** No trust list yet (the first start of a Prism that has one): the jars already there were in use, so they count. */
    private boolean trustEveryone;
    private Map<String, Object> prismSettings = new LinkedHashMap<>();
    private Thread thread;
    private volatile boolean running;
    private int cacheCounter;
    private boolean firstScan = true;
    /** What readers see; replaced (never changed) after each change. */
    private volatile List<State> view = Collections.emptyList();

    PluginManager(Path home, ClassLoader parent, Bus bus, Game game, Network network, CommandRegistry commands) {
        this.network = network;
        this.commands = commands;
        this.pluginsDir = home.resolve("plugins");
        this.cacheRoot = home.resolve("cache").resolve("plugins");
        this.cacheDir = cacheRoot.resolve(processId());
        this.dataDir = home.resolve("data");
        this.configDir = home.resolve("config");
        this.actionsDir = configDir.resolve("actions");
        this.prismConfig = new ConfigFile(configDir.resolve("prism.json"));
        this.trustFile = configDir.resolve(Catalog.TRUST_FILE);
        this.parent = new PluginParent(parent);
        this.bus = bus;
        this.game = game;
    }

    private java.util.function.BooleanSupplier showMessages = () -> true;
    private volatile PluginSettings coreSettings;

    /** Prism's own settings: saved and re-read with the plugins' on the same scan; app buttons as {@code prism.settings@<key>}. */
    void coreSettings(PluginSettings s) { coreSettings = s; }

    private volatile prism.core.menu.HudService hud;

    /** The HUD pieces service, before {@link #start}. */
    void hud(prism.core.menu.HudService h) { hud = h; }

    private volatile AlertService alerts;

    void alerts(AlertService a) { alerts = a; }

    private volatile SourceService sources;

    void sources(SourceService s) { sources = s; }

    private volatile HypixelService hypixel;

    void hypixel(HypixelService h) { hypixel = h; }

    private volatile TabService tab;

    void tab(TabService t) { tab = t; }

    private volatile NametagService nametags;

    void nametags(NametagService n) { nametags = n; }

    /** Whether "Loaded X" and similar lines go to chat (a Prism setting). Errors always do. */
    void showMessages(java.util.function.BooleanSupplier s) { showMessages = s; }

    private void message(String text) {
        if (text.startsWith("§c") || showMessages.getAsBoolean()) game.say(text);
        else log.info(text.replaceAll("§.", ""));
    }

    void start() {
        try {
            Files.createDirectories(pluginsDir);
            Files.createDirectories(cacheDir);
            Files.createDirectories(actionsDir);
            clearCaches();
            clearStaleActions();   // presses from long before this start are stale
        } catch (IOException e) {
            log.error("can't create plugin folders", e);
        }
        readPrismConfig(true);
        trustEveryone = !Files.exists(trustFile) && !prismSettings.containsKey("trusted");
        running = true;
        List<String> first;
        synchronized (life) {
            loadBuiltins();   // part of Prism, so not named in "Loaded ..."
            first = scan();
            if (trustEveryone) {
                trustEveryone = false;
                Catalog.trust(trustFile, null);   // makes the file: from now on, new jars need it or the player's yes
                savePrismConfig();
            }
            publish();
        }
        // Prism itself first, so the line says everything is ready, not just the plugins
        String prism = "Loaded §fPrism " + Prism.VERSION;
        message(first.isEmpty() ? prism : prism + "§7 with §f" + String.join("§7, §f", first));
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
        synchronized (life) {
            List<Entry> list = new ArrayList<>(entries.values());
            for (int i = list.size() - 1; i >= 0; i--) disable(list.get(i));
            entries.clear();
            publish();
        }
        unlockCache();
        clearDir(cacheDir);
        deleteQuietly(cacheDir);
    }

    /** Running plugins. */
    List<PluginInfo> plugins() {
        List<PluginInfo> out = new ArrayList<>();
        for (State s : view) if (s.enabled) out.add(s.info);
        return out;
    }

    /** Every plugin jar, running or not, sorted by name. Never waits. */
    List<State> states() { return view; }

    /** Makes {@link #view} match the entries. Call with {@link #life} held. */
    private void publish() {
        List<State> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            out.add(new State(e.file, e.info, e.loaded != null, e.error, e.loaded == null ? null : e.loaded.ctx.settings, e.source != null, e.iconImage));
        }
        // built-ins first, in their own order; then plugins by name
        out.sort((a, b) -> a.builtin != b.builtin ? (a.builtin ? -1 : 1)
                : a.builtin ? Integer.compare(builtinIndex(a.file), builtinIndex(b.file)) : a.name().compareToIgnoreCase(b.name()));
        view = Collections.unmodifiableList(out);
    }

    /** Prism's built-in categories, in menu order: {@code builtin/<name>.plugin} (a plugin jar) inside the core jar. */
    static final String[] BUILTINS = {"stats", "nicks", "tags", "lobby", "anticheat", "helpers", "visuals"};

    private static int builtinIndex(String file) {
        for (int i = 0; i < BUILTINS.length; i++) if (file.equals("builtin/" + BUILTINS[i] + ".jar")) return i;
        return BUILTINS.length;
    }

    /** Copies the built-in categories out of the core jar and opens them (before the plugins folder). */
    private void loadBuiltins() {
        for (String name : BUILTINS) {
            String file = "builtin/" + name + ".jar";
            Path out = cacheDir.resolve("builtin-" + name + ".jar");
            try (InputStream in = PluginManager.class.getResourceAsStream("/builtin/" + name + ".plugin")) {
                if (in == null) {
                    log.warn("built-in " + name + " is missing from this build");
                    continue;
                }
                Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                log.error("can't unpack built-in " + name, e);
                continue;
            }
            Entry e = new Entry(file, "builtin");
            e.source = out;
            try {
                e.info = readInfo(out, file);
                e.iconImage = readIcon(out, e.info);
            } catch (Throwable t) {
                e.error = t.getMessage();
                log.error("built-in " + name + " is broken: " + t.getMessage());
            }
            entries.put(file, e);
            if (e.info != null && !disabled.contains(e.info.id())) enable(e);
        }
    }

    /** Finds a plugin by id or name (any case). */
    State find(String idOrName) {
        for (State s : states()) {
            if (s.info != null && (s.info.id().equalsIgnoreCase(idOrName) || s.info.name().equalsIgnoreCase(idOrName))) return s;
        }
        return null;
    }

    /**
     * Switches a plugin on or off and remembers it. Returns what happened, for chat.
     * @throws IllegalArgumentException if there's no such plugin
     */
    String setEnabled(String idOrName, boolean on) {
        synchronized (life) {
            if (!running) return "Prism is stopping";
            State s = find(idOrName);
            if (s == null || s.info == null) throw new IllegalArgumentException("no plugin called '" + idOrName + "'");
            String id = s.info.id();
            boolean changed = on ? disabled.remove(id) : disabled.add(id);
            if (changed) savePrismConfig();
            String result;
            if (on && !changed && !s.enabled && s.error != null) {
                result = retry(id);   // switching on a plugin that failed: try again
            } else if (!changed) {
                return s.name() + " is already " + (on ? "on" : "off");
            } else {
                result = applyDisabled();
            }
            publish();
            return result;
        }
    }

    /**
     * {@link #setEnabled} on its own thread (starting a plugin can take a while, and the client thread
     * must never wait for it). {@code done} gets the result for chat.
     */
    void setEnabledLater(String idOrName, boolean on, java.util.function.Consumer<String> done) {
        Thread t = new Thread(() -> {
            String result;
            try {
                result = setEnabled(idOrName, on);
            } catch (IllegalArgumentException e) {
                result = "§c" + e.getMessage();
            } catch (Throwable e) {
                log.error("switching " + idOrName + " failed", e);
                result = "§cSwitching " + idOrName + " failed (see log)";
            }
            if (!result.isEmpty()) done.accept(result);
        }, "Prism Toggle");
        t.setDaemon(true);
        t.start();
    }

    /** Starts a plugin that failed before. Call with {@link #life} held. */
    private String retry(String id) {
        for (Entry e : entries.values()) {
            if (e.info == null || !e.info.id().equals(id) || e.loaded != null) continue;
            if (e.error != null && e.error.startsWith("id '")) return e.error;   // another jar has its id
            e.error = null;
            return enable(e) ? "Enabled §f" + e.info.name() : "";
        }
        return "";
    }

    private void loop() {
        while (running) {
            try {
                Thread.sleep(SCAN_MS);
            } catch (InterruptedException e) {
                return;
            }
            try {
                List<String> changed = new ArrayList<>();
                boolean listChanged = readPrismConfig(false);
                synchronized (life) {
                    if (!running) return;
                    if (listChanged) {
                        String applied = applyDisabled();
                        if (!applied.isEmpty()) changed.add(applied);
                    }
                    changed.addAll(scan());
                    publish();
                }
                if (!changed.isEmpty()) message(String.join("§7, ", changed));
                syncSettings();
                runActions();
            } catch (Throwable t) {
                // keep going: one bad file must not end hot reload and settings sync for the session
                log.error("plugin scan failed", t);
            }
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
        synchronized (life) {
            prismSettings = m;
            trusted.clear();
            Object t = m.get("trusted");
            if (t instanceof List) for (Object o : (List<?>) t) if (o instanceof String) trusted.add((String) o);
            if (now.equals(disabled)) return false;
            disabled.clear();
            disabled.addAll(now);
        }
        return true;
    }

    /** Call with {@link #life} held. Keeps whatever else the app put in the file meanwhile. */
    private void savePrismConfig() {
        try {
            for (int attempt = 0; attempt < 3; attempt++) {
                Map<String, Object> fresh = prismConfig.readIfChanged();
                if (fresh != null) prismSettings = fresh;
                Map<String, Object> m = new LinkedHashMap<>(prismSettings);
                m.put("disabled", new ArrayList<Object>(disabled));
                m.put("trusted", new ArrayList<Object>(trusted));
                m.put("untrusted", new ArrayList<Object>(untrusted));
                if (prismConfig.writeIfUnchanged(m)) {
                    prismSettings = m;
                    return;
                }
            }
            log.warn("prism.json keeps changing; not saved");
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
            if (want && e.untrusted) {
                // the player turned it on: their yes for this plugin, from now on
                e.untrusted = false;
                trusted.add(e.info.id());
                untrusted.remove(e.info.id());
                savePrismConfig();
                log.info(e.file + " turned on although it isn't from the Prism catalog");
            }
            if (want && e.loaded == null && e.error == null) {
                if (enable(e)) done.add("Enabled §f" + e.info.name());
            } else if (!want && e.loaded != null) {
                disable(e);
                done.add("Disabled §f" + e.info.name());
            }
        }
        return String.join("§7, ", done);
    }

    // ------------------------------------------------------------------ folder scan

    /** One pass over the folder. Returns what changed, e.g. "Loaded Example" or "Reloaded Example". Call with {@link #life} held. */
    private List<String> scan() {
        List<String> done = new ArrayList<>();
        Map<String, String> now = new HashMap<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(pluginsDir, "*.jar")) {
            for (Path p : ds) {
                try {
                    now.put(p.getFileName().toString(), Files.size(p) + ":" + Files.getLastModifiedTime(p).toMillis());
                } catch (IOException ignored) {
                }
            }
        } catch (IOException | java.nio.file.DirectoryIteratorException e) {
            log.error("can't read plugins folder", e);
            return done;
        }
        for (String name : new ArrayList<>(entries.keySet())) {
            if (entries.get(name).source != null) continue;   // a built-in: not in the plugins folder
            if (!now.containsKey(name)) {
                Entry gone = entries.get(name);
                if (gone.info != null && untrusted.remove(gone.info.id())) savePrismConfig();
                disable(entries.remove(name));
                log.info(name + " removed");
                // a jar turned away for using this one's id gets another look below
                for (Entry other : entries.values()) {
                    if (other.loaded == null && other.error != null && other.error.endsWith("already used by " + name)) {
                        other.signature = "";
                    }
                }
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
            if (e.info != null && e.untrusted) {
                untrusted.add(e.info.id());
                if (disabled.add(e.info.id())) {
                    message("§e" + e.info.name() + " isn't from the Prism catalog, so it's off. Turn it on in Plugins if you trust it.");
                    log.warn(name + " isn't from the Prism catalog: off until the player turns it on");
                }
                savePrismConfig();
                continue;
            }
            if (e.info != null) untrusted.remove(e.info.id());
            if (e.info == null || disabled.contains(e.info.id())) continue;
            if (enable(e)) done.add(firstScan ? e.info.name() : (reload ? "Reloaded §f" : "Loaded §f") + e.info.name());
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
            e.iconImage = readIcon(pluginsDir.resolve(file), e.info);
            if (trustEveryone) trusted.add(e.info.id());
            else e.untrusted = !trusted.contains(e.info.id()) && !Catalog.trusted(trustFile, Files.readAllBytes(pluginsDir.resolve(file)));
            for (Entry other : entries.values()) {
                if (other.info != null && other.info.id().equals(e.info.id())) {
                    throw new IOException("id '" + e.info.id() + "' already used by "
                            + (other.source != null ? "the built-in " + other.info.name() : other.file));
                }
            }
        } catch (Throwable t) {
            e.error = t.getMessage();
            log.error("can't load " + file + ": " + t.getMessage());
            message("§c" + (t.getMessage() != null && t.getMessage().contains("needs Prism") ? t.getMessage() : file + " failed to load (see log)"));
        }
        return e;
    }

    private boolean enable(Entry e) {
        Path copy = cacheDir.resolve((cacheCounter++) + "-" + e.file.replace('/', '-'));
        URLClassLoader cl = null;
        Loaded l = null;
        try {
            Files.createDirectories(cacheDir);   // in case something removed it
            Files.copy(e.source != null ? e.source : pluginsDir.resolve(e.file), copy, StandardCopyOption.REPLACE_EXISTING);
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
            boolean newerApi = t instanceof LinkageError && String.valueOf(t.getMessage()).contains("prism/api")
                    || t instanceof LinkageError && String.valueOf(t.getMessage()).contains("prism.api");
            // built for a newer Java than the game runs (vanilla and Forge 1.8.9 run Java 8, Lunar newer)
            boolean newerJava = t instanceof UnsupportedClassVersionError;
            e.error = newerApi ? "Made for a newer Prism. Update Prism to use it."
                    : newerJava ? "Built for a newer Java than this game runs (Java " + javaVersion() + ")."
                    : "Failed to start: " + t;
            message("§c" + e.info.name() + (newerApi ? " needs a newer Prism"
                    : newerJava ? " doesn't run on this game's Java " + javaVersion() : " failed to load (see log)"));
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
        for (State s : view) if (s.settings != null) list.add(s.settings);
        if (coreSettings != null) list.add(coreSettings);
        for (PluginSettings s : list) {
            s.reloadIfChanged();
            s.flush();
        }
    }

    /** Removes app button presses older than a minute (another running game handles fresh ones). */
    private void clearStaleActions() {
        long old = System.currentTimeMillis() - 60_000;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(actionsDir)) {
            for (Path p : ds) {
                try {
                    if (Files.getLastModifiedTime(p).toMillis() < old) deleteQuietly(p);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException | java.nio.file.DirectoryIteratorException ignored) {
        }
    }

    /** Buttons pressed in the desktop app: files named {@code <pluginid>@<setting key>} in config/actions. */
    private void runActions() {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(actionsDir)) {
            for (Path p : ds) files.add(p);
        } catch (IOException | java.nio.file.DirectoryIteratorException e) {
            return;
        }
        for (Path p : files) {
            String name = p.getFileName().toString();
            deleteQuietly(p);
            int at = name.indexOf('@');
            if (at <= 0) continue;
            String owner = name.substring(0, at), key = name.substring(at + 1);
            if (owner.equals(SourceService.FILE_OWNER)) {   // the app's Sources and keys page
                SourceService src = sources;
                if (src != null) src.action(key);
                continue;
            }
            PluginSettings.SettingImpl<?> setting;
            if (owner.equals(CORE_SETTINGS)) {
                setting = coreSettings == null ? null : coreSettings.impl(key);
            } else {
                State s = find(owner);
                setting = s == null || s.settings == null ? null : s.settings.impl(key);
            }
            if (setting != null) setting.press();
            else log.warn("button " + name + ": no such plugin or setting");
        }
    }

    // ------------------------------------------------------------------ helpers

    /** A jar's plugin.properties, read the way the loader reads it (UTF-8, like the app). */
    static Properties readProperties(Path jar, String file) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry("plugin.properties");
            if (entry == null) throw new IOException(file + " has no plugin.properties");
            if (entry.getSize() > 64 * 1024) throw new IOException(file + ": plugin.properties is too big");
            Properties p = new Properties();
            try (InputStream in = zip.getInputStream(entry)) {
                byte[] buf = new byte[64 * 1024 + 1];   // the size in the zip can lie: read at most 64 KB
                int n = 0, r;
                while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
                if (n > 64 * 1024) throw new IOException(file + ": plugin.properties is too big");
                p.load(new java.io.InputStreamReader(new java.io.ByteArrayInputStream(buf, 0, n), java.nio.charset.StandardCharsets.UTF_8));
            }
            return p;
        }
    }

    private static PluginInfo readInfo(Path jar, String file) throws IOException {
        try {
            Properties p = readProperties(jar, file);
            String id = p.getProperty("id"), main = p.getProperty("main");
            if (id == null || main == null) throw new IOException(file + ": plugin.properties needs id and main");
            if (!validId(id)) throw new IOException(file + ": id must be lowercase letters, digits, - or _ (and not a Windows device name)");
            if (id.equals("prism")) throw new IOException(file + ": the id 'prism' is reserved");
            PluginInfo info = new PluginInfo(id, cap(p.getProperty("name", id), 60), cap(p.getProperty("version", "0"), 40), main,
                    cap(p.getProperty("description", ""), 300), p.getProperty("prism", ""), cap(p.getProperty("icon", "").trim(), 120));
            if (!info.minPrism().isEmpty() && Versions.compare(info.minPrism(), Prism.VERSION) > 0) {
                throw new IOException(info.name() + " needs Prism " + info.minPrism() + " or newer (this is " + Prism.VERSION + ")");
            }
            return info;
        } catch (java.util.zip.ZipException e) {
            throw new IOException(file + " is not a valid jar");
        }
    }

    /** Biggest icon=<file>.png Prism reads (bytes, and pixels across). */
    static final int ICON_BYTES = 256 * 1024, ICON_PIXELS = 512;

    /**
     * A plugin's own icon: icon=<path>.png inside its jar. Null for a named icon, none, or a PNG that
     * can't be read (the menu then shows the default icon; the reason goes to the log).
     */
    private java.awt.image.BufferedImage readIcon(Path jar, PluginInfo info) {
        String path = info.icon();
        if (!path.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) return null;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry(path.startsWith("/") ? path.substring(1) : path);
            if (entry == null) throw new IOException("no " + path + " in the jar");
            byte[] buf = new byte[ICON_BYTES + 1];
            int n = 0, r;
            try (InputStream in = zip.getInputStream(entry)) {
                while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
            }
            if (n > ICON_BYTES) throw new IOException(path + " is over " + ICON_BYTES / 1024 + " KB");
            return decodeIcon(buf, n, path);
        } catch (Throwable t) {
            log.warn(info.name() + "'s icon: " + t.getMessage());
            return null;
        }
    }

    /** Decodes a PNG, checking the size in its header first so a huge picture is never set aside in memory. */
    static java.awt.image.BufferedImage decodeIcon(byte[] buf, int n, String path) throws IOException {
        try (javax.imageio.stream.ImageInputStream in = new javax.imageio.stream.MemoryCacheImageInputStream(
                new java.io.ByteArrayInputStream(buf, 0, n))) {
            java.util.Iterator<javax.imageio.ImageReader> readers = javax.imageio.ImageIO.getImageReadersByFormatName("png");
            if (!readers.hasNext()) throw new IOException("can't read PNGs here");
            javax.imageio.ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w, h;
                try {
                    w = reader.getWidth(0);
                    h = reader.getHeight(0);
                } catch (IOException e) {
                    throw new IOException(path + " is not a PNG");
                }
                if (w > ICON_PIXELS || h > ICON_PIXELS) throw new IOException(path + " is over " + ICON_PIXELS + " pixels across");
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    /** Text a plugin or the website gives, cut to a length the menu can draw every frame. */
    static String cap(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "\u2026";
    }

    /** Ids used in file names: lowercase letters, digits, - and _, and no Windows device name ("con.jar" can't be a file there). */
    static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9][a-z0-9_-]*") && !id.matches("con|prn|aux|nul|com[0-9]|lpt[0-9]");
    }

    private static void clearDir(Path dir) {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) deleteQuietly(p);
        } catch (IOException ignored) {
        }
    }

    /**
     * Empties this game's cache folder and removes what other games left behind. A game still
     * running holds its copies open, so on Windows they stay put; the rest is from games that closed.
     */
    private void clearCaches() {
        clearDir(cacheDir);
        lockCache();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(cacheRoot)) {
            for (Path p : ds) {
                if (p.equals(cacheDir) || heldByAnotherGame(p)) continue;
                if (Files.isDirectory(p)) clearDir(p);
                deleteQuietly(p);   // a folder only goes once it's empty
            }
        } catch (IOException ignored) {
        }
    }

    /** Held while this game runs: tells other games (on any system) that this cache folder is in use. */
    private java.nio.channels.FileChannel cacheLockFile;
    private java.nio.channels.FileLock cacheLock;

    private void lockCache() {
        try {
            cacheLockFile = java.nio.channels.FileChannel.open(cacheDir.resolve(".lock"),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
            cacheLock = cacheLockFile.tryLock();
        } catch (IOException | RuntimeException e) {
            log.warn("can't lock the plugin cache: " + e.getMessage());
        }
    }

    private void unlockCache() {
        try {
            if (cacheLock != null) cacheLock.release();
            if (cacheLockFile != null) cacheLockFile.close();
        } catch (IOException ignored) {
        }
        cacheLock = null;
        cacheLockFile = null;
    }

    /** True when another running game holds that cache folder's lock. */
    private static boolean heldByAnotherGame(Path dir) {
        Path lock = dir.resolve(".lock");
        if (!Files.isRegularFile(lock)) return false;
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock l = ch.tryLock();
            if (l == null) return true;
            l.release();
            return false;
        } catch (java.nio.channels.OverlappingFileLockException e) {
            return true;   // this JVM (an earlier Prism not yet unloaded)
        } catch (IOException e) {
            return true;   // can't tell: leave it
        }
    }

    /** This game's process id ("pid@host" on Java 8), or a random name if it can't be read. */
    private static String processId() {
        String name = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
        int at = name.indexOf('@');
        String pid = at > 0 ? name.substring(0, at) : "";
        return pid.matches("\\d+") ? pid : "game-" + Long.toHexString(System.nanoTime());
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

    /**
     * Parent of every plugin's class loader: {@code prism.api} from the core, everything else from the
     * game. Prism's internals ({@code prism.core}, the bundled ASM) stay hidden, so no plugin comes to
     * depend on them and breaks when they change.
     */
    static final class PluginParent extends ClassLoader {
        static { registerAsParallelCapable(); }

        private final ClassLoader core;

        PluginParent(ClassLoader core) {
            super(core.getParent());
            this.core = core;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("prism.api.")) return core.loadClass(name);
            if (name.startsWith("prism.")) throw new ClassNotFoundException(name + " is not part of Prism's API");
            return super.loadClass(name, resolve);
        }
    }

    private static final class Entry {
        final String file;
        /** A built-in's unpacked jar; null for a jar in the plugins folder. */
        Path source;
        String signature;
        PluginInfo info;
        Loaded loaded;
        String error;
        /** In the plugins folder by hand (not from the catalog) and the player hasn't said yes yet: kept off. */
        boolean untrusted;
        /** icon=<file>.png, read from the jar; null for a named or the default icon. */
        java.awt.image.BufferedImage iconImage;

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
        private final prism.core.menu.HudService.Owned hudPieces;
        private final AlertService.Owned alertKinds;
        private final SourceService.Owned webSources;
        private final TabService.Owned tabList;
        private final NametagService.Owned nametagLines;
        private final prism.api.screen.Screens windows;
        private final OwnedGame ownGame;

        Context(PluginInfo info) {
            this.info = info;
            this.log = CoreLog.forSource(info.id());
            this.ownGame = new OwnedGame(game, log);
            this.events = bus.owned(info.id());
            this.tasks = new Tasks.Owned(log);
            this.cmds = commands.owned(info.id(), info.name());
            this.settings = new PluginSettings(info, configDir, log);
            prism.core.menu.HudService h = hud;
            this.hudPieces = h == null ? null : h.owned(info.id(), log);
            this.windows = h == null ? null : h.screens(info.name());
            AlertService a = alerts;
            this.alertKinds = a == null ? null : a.owned(info.id(), info.name(), settings);
            SourceService src = sources;
            this.webSources = src == null ? null : src.owned(info.name());
            SourceService.Owned own = webSources;
            if (own != null) settings.customHost(new PluginSettings.CustomHost() {
                public prism.api.source.Source custom(String url, String what) { return own.custom(url, what); }
                public void forget(String url) { own.forget(url); }
            });
            TabService tb = tab;
            this.tabList = tb == null ? null : tb.owned(info.name());
            NametagService nt = nametags;
            this.nametagLines = nt == null ? null : nt.owned(info.name());
        }

        @Override public PluginInfo info() { return info; }
        @Override public Logger log() { return log; }
        @Override public EventBus events() { return events; }
        @Override public Scheduler scheduler() { return tasks; }
        @Override public Game game() { return ownGame; }
        @Override public Network network() { return network; }
        @Override public Commands commands() { return cmds; }
        @Override public Settings settings() { return settings; }

        @Override
        public prism.api.hud.Hud hud() {
            if (hudPieces == null) throw new IllegalStateException("no HUD in this game");
            return hudPieces;
        }

        @Override
        public prism.api.alert.Alerts alerts() {
            if (alertKinds == null) throw new IllegalStateException("no alerts in this game");
            return alertKinds;
        }

        @Override
        public prism.api.source.Sources sources() {
            if (webSources == null) throw new IllegalStateException("no sources in this game");
            return webSources;
        }

        @Override
        public prism.api.tab.TabList tab() {
            if (tabList == null) throw new IllegalStateException("no tab list in this game");
            return tabList;
        }

        @Override
        public prism.api.screen.Screens screens() {
            if (windows == null) throw new IllegalStateException("no screens in this game");
            return windows;
        }

        @Override
        public prism.api.nametag.Nametags nametags() {
            if (nametagLines == null) throw new IllegalStateException("no name tags in this game");
            return nametagLines;
        }

        @Override
        public prism.api.hypixel.Hypixel hypixel() {
            HypixelService h = hypixel;
            if (h == null) throw new IllegalStateException("no Hypixel Mod API in this game");
            return h;
        }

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
            ownGame.close();
            events.close();
            tasks.close();
            cmds.close();
            if (hudPieces != null) hudPieces.close();
            if (alertKinds != null) alertKinds.close();
            if (webSources != null) webSources.close();
            if (tabList != null) tabList.close();
            if (nametagLines != null) nametagLines.close();
            if (windows != null) windows.close();
            settings.close();
        }
    }

    /** The game's Java version: 8, 17, 21... */
    private static String javaVersion() {
        String v = System.getProperty("java.specification.version", "?");
        return v.startsWith("1.") ? v.substring(2) : v;
    }
}
