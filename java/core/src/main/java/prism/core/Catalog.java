package prism.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import prism.api.Logger;
import prism.api.json.Json;

/**
 * The plugin catalog for the in-game menu and {@code /prism install}: the plugins approved on the
 * website, which pins each release's jar (URL, size, SHA-256) at approval. Same rules as the app's:
 * a jar only from that plugin's own GitHub releases, matching size, hash and its own id, written
 * atomically into plugins/ (over the plugin's current file when updating). Hot reload loads it.
 */
final class Catalog {
    static final String URL = "https://bedwars-backend.onrender.com/site/plugins/catalog";
    private static final long MAX_JAR = 20L << 20;

    static final class Entry {
        final String id, name, author, description, category, version, prism, page, repo, jarUrl, sha256;
        final long size;

        Entry(String id, String name, String author, String description, String category, String version,
              String prism, String page, String repo, String jarUrl, long size, String sha256) {
            this.id = id;
            this.repo = repo;
            this.name = name;
            this.author = author;
            this.description = description;
            this.category = category;
            this.version = version;
            this.prism = prism;
            this.page = page;
            this.jarUrl = jarUrl;
            this.size = size;
            this.sha256 = sha256;
        }

        /** True when it needs a newer Prism than this one. */
        boolean needsNewerPrism() {
            return prism != null && compare(prism, Prism.VERSION) > 0;
        }
    }

    private final String url, downloads;
    private final Path pluginsDir;
    private final Logger log;
    private volatile List<Entry> entries;     // null until loaded
    private volatile String error;
    private volatile boolean loading;
    private volatile long loadedAt, triedAt;
    /** Run when the load that's going on ends; guards starting a load. */
    private final List<Runnable> waiting = new ArrayList<>();
    private final Set<String> installing = ConcurrentHashMap.newKeySet();
    /** Why the last install of a plugin failed, by id (cleared when it's tried again). */
    private final Map<String, String> failed = new ConcurrentHashMap<>();
    /** Versions installed since the game started, by id: shown as installed until hot reload loads them. */
    private final Map<String, String> installed = new ConcurrentHashMap<>();

    Catalog(Path pluginsDir, Logger log) {
        // the stand-in game's test points these at a local server
        this(System.getProperty("prism.catalog.url", URL), System.getProperty("prism.catalog.downloads", "https://github.com/"),
                pluginsDir, log);
    }

    Catalog(String url, String downloads, Path pluginsDir, Logger log) {
        this.url = url;
        this.downloads = downloads;
        this.pluginsDir = pluginsDir;
        this.log = log;
    }

    List<Entry> entries() { return entries; }
    String error() { return error; }
    boolean loading() { return loading; }
    boolean installing(String id) { return installing.contains(id); }
    String failed(String id) { return failed.get(id); }
    /** By id; by name only when no id matches and exactly one plugin has that name. */
    Entry find(String id) {
        List<Entry> list = entries;
        if (list == null) return null;
        for (Entry e : list) if (e.id.equalsIgnoreCase(id)) return e;
        Entry named = null;
        for (Entry e : list) {
            if (!e.name.equalsIgnoreCase(id)) continue;
            if (named != null) return null;
            named = e;
        }
        return named;
    }
    String justInstalled(String id) { return installed.get(id); }

    /**
     * Loads the list on a Prism thread, unless it's loading, was loaded in the last 5 minutes or
     * failed in the last 30 seconds (`force` skips those two). `done` runs once it's there or failed.
     */
    void load(boolean force, Runnable done) {
        synchronized (waiting) {
            long now = System.currentTimeMillis();
            boolean fresh = entries != null && now - loadedAt < 300_000;
            boolean failedLately = error != null && now - triedAt < 30_000;
            if (loading) {
                if (done != null) waiting.add(done);
                return;
            }
            if (!force && (fresh || failedLately)) {
                if (done != null) done.run();
                return;
            }
            loading = true;
            triedAt = now;
            if (done != null) waiting.add(done);
        }
        thread("Prism Catalog", () -> {
            List<Runnable> run;
            try {
                entries = parse(Json.parse(new String(get(url, 4L << 20, 90_000), StandardCharsets.UTF_8)), downloads);
                error = null;
                loadedAt = System.currentTimeMillis();
            } catch (Exception e) {
                error = "Couldn't load plugins: " + message(e);
            } finally {
                synchronized (waiting) {
                    loading = false;
                    run = new ArrayList<>(waiting);
                    waiting.clear();
                }
            }
            for (Runnable r : run) r.run();
        });
    }

    /** Installs or updates `e` on a Prism thread; `done` gets null or why it failed. */
    void install(Entry e, String existingFile, Consumer<String> done) {
        if (!installing.add(e.id)) return;
        failed.remove(e.id);
        thread("Prism Install", () -> {
            String result = null;
            try {
                installNow(e, existingFile);
                installed.put(e.id, e.version);
                log.info("installed " + e.id + " " + e.version);
            } catch (Exception x) {
                result = message(x);
                failed.put(e.id, result);
                log.warn("can't install " + e.id + ": " + result);
            } finally {
                installing.remove(e.id);
            }
            if (done != null) done.accept(result);
        });
    }

    void installNow(Entry e, String existingFile) throws IOException {
        Path sourcesFile = pluginsDir.resolveSibling("config").resolve("plugin-sources.txt");
        Map<String, String> sources = readSources(sourcesFile);
        // an update must come from the GitHub project the plugin was first installed from, whatever
        // the website says now (the app checks the same, see catalog.rs)
        String was = sources.get(e.id);
        if (existingFile != null && was != null && !was.equals(e.repo)) {
            throw new IOException("this update comes from another GitHub project (" + e.repo + ") than the one you installed ("
                    + was + "); remove the plugin first to switch");
        }
        byte[] jar = get(e.jarUrl, MAX_JAR, 30_000);
        if (jar.length != e.size) throw new IOException("the download is incomplete");
        if (!sha256(jar).equals(e.sha256)) throw new IOException("the download doesn't match the approved release");
        String name = existingFile != null && existingFile.endsWith(".jar") && !existingFile.contains("/")
                && !existingFile.contains("\\") && !existingFile.contains("..") ? existingFile : e.id + ".jar";
        Files.createDirectories(pluginsDir);
        Path tmp = pluginsDir.resolve(name + ".download");
        Files.write(tmp, jar);
        try {
            // the id is read from the saved file exactly the way the loader will read it
            String id;
            try {
                id = PluginManager.readProperties(tmp, name).getProperty("id");
            } catch (IOException x) {
                id = null;
            }
            if (!e.id.equals(id)) throw new IOException("the download isn't the plugin it says");
            trust(pluginsDir.resolveSibling("config").resolve(TRUST_FILE), jar);   // before the loader sees the jar
            Files.move(tmp, pluginsDir.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException x) {
            Files.deleteIfExists(tmp);
            throw x;
        }
        sources.put(e.id, e.repo);
        writeSources(sourcesFile, sources);
    }

    /** In config: the SHA-256 of each plugin jar installed from the catalog, one per line (shared with the app). */
    static final String TRUST_FILE = "plugin-trust.txt";

    /** Whether this jar is one the catalog installed (by the app or in game). */
    static boolean trusted(Path file, byte[] jar) {
        try {
            String sha = sha256(jar);
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) if (line.trim().equalsIgnoreCase(sha)) return true;
        } catch (IOException ignored) {
            // no file yet: nothing installed from the catalog
        }
        return false;
    }

    /** Adds a jar's SHA-256 to the list (null: just makes the file). */
    static synchronized void trust(Path file, byte[] jar) {
        try {
            Files.createDirectories(file.getParent());
            List<String> lines = Files.exists(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
            if (jar != null) {
                String sha = sha256(jar);
                if (lines.contains(sha)) return;
                lines.add(sha);
            } else if (Files.exists(file)) {
                return;
            }
            while (lines.size() > 500) lines.remove(0);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            CoreLog.forSource("plugins").warn("can't save " + file.getFileName() + ": " + e.getMessage());
        }
    }

    /** config/plugin-sources.txt: "id=owner/repo" for each plugin installed from the website (shared with the app). */
    static Map<String, String> readSources(Path file) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String id = line.substring(0, eq).trim(), repo = line.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
                if (PluginManager.validId(id) && !repo.isEmpty()) out.put(id, repo);
            }
        } catch (IOException ignored) {
            // none yet
        }
        return out;
    }

    private void writeSources(Path file, Map<String, String> sources) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> s : sources.entrySet()) sb.append(s.getKey()).append('=').append(s.getValue()).append('\n');
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + "." + Long.toHexString(System.nanoTime()) + ".tmp");
            Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException x) {
            log.warn("can't save " + file.getFileName() + ": " + x.getMessage());
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Reads the catalog JSON; entries that don't hold up are left out. */
    static List<Entry> parse(Object json, String downloads) {
        List<Entry> out = new ArrayList<>();
        Object list = json instanceof Map ? ((Map<?, ?>) json).get("plugins") : null;
        if (!(list instanceof List)) return out;
        for (Object o : (List<?>) list) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> p = (Map<?, ?>) o;
            Object jarObj = p.get("jar");
            Map<?, ?> jar = jarObj instanceof Map ? (Map<?, ?>) jarObj : Collections.emptyMap();
            String id = str(p.get("id")), repo = str(p.get("repo")), jarUrl = str(jar.get("url"));
            String sha = str(jar.get("sha256")).toLowerCase(Locale.ROOT);
            long size = jar.get("size") instanceof Number ? ((Number) jar.get("size")).longValue() : 0;
            String allowed = (downloads + repo + "/releases/download/").toLowerCase(Locale.ROOT);
            // what's left after ".../releases/download/" is exactly "<tag>/<file>"
            String rest = jarUrl.length() >= allowed.length() ? jarUrl.substring(allowed.length()) : "";
            String[] parts = rest.split("/", -1);
            boolean ok = PluginManager.validId(id) && !builtinId(id) && validRepo(repo)
                    && jarUrl.toLowerCase(Locale.ROOT).startsWith(allowed) && !jarUrl.contains("..")
                    && jarUrl.chars().noneMatch(c -> "%?#\\".indexOf(c) >= 0)
                    && parts.length == 2 && !parts[0].isEmpty() && !parts[1].isEmpty()
                    && sha.matches("[0-9a-f]{64}") && size > 0 && size <= MAX_JAR;
            if (!ok) continue;
            String name = str(p.get("name"));
            String prism = str(p.get("prism"));
            out.add(new Entry(id, PluginManager.cap(name.isEmpty() ? id : name, 60), PluginManager.cap(str(p.get("author")), 40),
                    PluginManager.cap(str(p.get("description")), 300), PluginManager.cap(str(p.get("category")), 30),
                    PluginManager.cap(str(p.get("version")), 40), prism.isEmpty() ? null : prism, str(p.get("page")),
                    repo.toLowerCase(Locale.ROOT), jarUrl, size, sha));
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    /** "owner/name" as GitHub allows them. */
    static boolean validRepo(String repo) {
        int slash = repo.indexOf('/');
        if (slash < 0) return false;
        String owner = repo.substring(0, slash), name = repo.substring(slash + 1);
        return owner.matches("[A-Za-z0-9-]{1,39}") && name.matches("[A-Za-z0-9._-]{1,100}") && !name.equals(".") && !name.equals("..");
    }

    /** A built-in plugin's id (or Prism's): the website can't offer one in its place. */
    static boolean builtinId(String id) {
        return id.equals("prism") || java.util.Arrays.asList(PluginManager.BUILTINS).contains(id);
    }

    static int compare(String a, String b) { return Versions.compare(a, b); }

    static String sha256(byte[] data) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** GET with redirects (GitHub sends downloads elsewhere), at most `max` bytes. */
    private static byte[] get(String url, long max, int readTimeoutMs) throws IOException {
        for (int hops = 0; hops < 5; hops++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection && Tls.factory() != null) {
                ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(Tls.factory());
            }
            c.setConnectTimeout(15_000);
            c.setReadTimeout(readTimeoutMs);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "Prism/" + Prism.VERSION);
            int code = c.getResponseCode();
            if (code / 100 == 3 && c.getHeaderField("Location") != null) {
                String next = new URL(new URL(url), c.getHeaderField("Location")).toString();
                c.disconnect();
                if (url.startsWith("https:") && !next.startsWith("https:")) throw new IOException("insecure redirect");
                url = next;
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new IOException("the server answered " + code);
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[64 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if (out.size() > max) throw new IOException("the download is too big");
                }
                return out.toByteArray();
            }
        }
        throw new IOException("too many redirects");
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    private static String message(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }
}
