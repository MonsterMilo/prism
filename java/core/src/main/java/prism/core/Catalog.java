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
import prism.core.config.Json;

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
        final String id, name, author, description, category, version, prism, page, jarUrl, sha256;
        final long size;

        Entry(String id, String name, String author, String description, String category, String version,
              String prism, String page, String jarUrl, long size, String sha256) {
            this.id = id;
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
    Entry find(String id) {
        List<Entry> list = entries;
        if (list != null) for (Entry e : list) if (e.id.equalsIgnoreCase(id) || e.name.equalsIgnoreCase(id)) return e;
        return null;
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
        byte[] jar = get(e.jarUrl, MAX_JAR, 30_000);
        if (jar.length != e.size) throw new IOException("the download is incomplete");
        if (!sha256(jar).equals(e.sha256)) throw new IOException("the download doesn't match the approved release");
        if (!e.id.equals(jarId(jar))) throw new IOException("the download isn't the plugin it says");
        String name = existingFile != null && existingFile.endsWith(".jar") && !existingFile.contains("/")
                && !existingFile.contains("\\") && !existingFile.contains("..") ? existingFile : e.id + ".jar";
        Files.createDirectories(pluginsDir);
        Path tmp = pluginsDir.resolve(name + ".download");
        Files.write(tmp, jar);
        try {
            Files.move(tmp, pluginsDir.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException x) {
            Files.deleteIfExists(tmp);
            throw x;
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
            boolean ok = id.matches("[a-z0-9][a-z0-9_-]*") && !repo.isEmpty() && !repo.contains("..")
                    && jarUrl.toLowerCase(Locale.ROOT).startsWith(allowed) && !jarUrl.contains("..")
                    && sha.matches("[0-9a-f]{64}") && size > 0 && size <= MAX_JAR;
            if (!ok) continue;
            String name = str(p.get("name"));
            String prism = str(p.get("prism"));
            out.add(new Entry(id, name.isEmpty() ? id : name, str(p.get("author")), str(p.get("description")),
                    str(p.get("category")), str(p.get("version")), prism.isEmpty() ? null : prism, str(p.get("page")),
                    jarUrl, size, sha));
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    /** "1.10.0" vs "1.9.2" like Comparator; 0 when either isn't made of numbers. */
    static int compare(String a, String b) {
        String[] x = a.trim().split("\\."), y = b.trim().split("\\.");
        try {
            for (int i = 0; i < Math.max(x.length, y.length); i++) {
                long d = (i < x.length ? Long.parseLong(x[i]) : 0) - (i < y.length ? Long.parseLong(y[i]) : 0);
                if (d != 0) return d > 0 ? 1 : -1;
            }
        } catch (NumberFormatException e) {
            return 0;
        }
        return 0;
    }

    /** The id in a jar's plugin.properties, or null. */
    static String jarId(byte[] jar) throws IOException {
        try (ZipInputStream in = new ZipInputStream(new java.io.ByteArrayInputStream(jar))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                if (e.getName().equals("plugin.properties")) {
                    Properties p = new Properties();
                    p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
                    return p.getProperty("id");
                }
            }
        }
        return null;
    }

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
