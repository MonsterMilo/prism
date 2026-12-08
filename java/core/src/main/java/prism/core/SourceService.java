package prism.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import prism.api.Logger;
import prism.api.source.Reply;
import prism.api.source.Source;
import prism.api.source.Sources;
import prism.core.config.ConfigFile;
import prism.core.menu.MenuModel;

/**
 * Sources and keys: web APIs plugins use with the player's own keys. Keys are saved in
 * {@code config/prism.sources.json}, encrypted for the Windows user (DPAPI, through the agent; the
 * app uses the same), and only ever added to requests for the source's own host, so plugins aren't
 * handed them. What's declared and how each key's last test went goes to
 * {@code config/prism.sources.state.json} for the app.
 */
final class SourceService {
    static final String HYPIXEL = "hypixel";
    /** App button presses for this page are {@code config/actions/prism.sources@test} and {@code prism.sources@test.<id>} (no plugin id has a dot). */
    static final String FILE_OWNER = "prism.sources";
    private static final String KEY = "[A-Za-z0-9][A-Za-z0-9_-]*";
    private static final String HOST = "[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+(:[0-9]{1,5})?";
    private static final int MAX_BODY = 8 * 1024 * 1024;
    /** Tests only: hosts asked over plain http (a local stand-in server), from -Dprism.sources.http=host:port,... */
    /** {@link Source#key} for a key that goes in the path, where the path says {key}. */
    static final String IN_PATH = "{key}";
    private static final List<String> PLAIN_HTTP = java.util.Arrays.asList(System.getProperty("prism.sources.http", "").split(","));
    /** Requests Prism keeps back from Hypixel's limit, so a burst can't run it out. */
    private static final int HYPIXEL_FLOOR = 3;
    /** Tests only: requests for these hosts go to a stand-in, from -Dprism.sources.stand-in=host=127.0.0.1:port,... */
    private static final java.util.Map<String, String> STAND_IN = new java.util.HashMap<>();

    static {
        for (String pair : System.getProperty("prism.sources.stand-in", "").split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) STAND_IN.put(pair.substring(0, eq), pair.substring(eq + 1));
        }
    }

    private final ConfigFile store, stateFile;
    private final Logger log;
    private final boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    private final ScheduledThreadPoolExecutor web;

    // guarded by this
    private final Map<String, Def> defs = new LinkedHashMap<>();
    private final Map<String, String> keys = new HashMap<>();   // id -> stored form ("dpapi:..." / "plain:...")
    private final Set<String> off = new LinkedHashSet<>();
    private final Map<String, Object> extra = new LinkedHashMap<>();   // keys of the file we don't know: kept
    private boolean stateDirty = true;
    // Hypixel's limit, from its RateLimit-* headers
    private int hyRemaining = -1;
    private long hyResetAt, hyBlockedUntil;

    SourceService(Path configDir, Logger log) {
        this.store = new ConfigFile(configDir.resolve("prism.sources.json"));
        this.stateFile = new ConfigFile(configDir.resolve("prism.sources.state.json"));
        this.log = log;
        web = new ScheduledThreadPoolExecutor(6, r -> {
            Thread t = new Thread(r, "Prism Web");
            t.setDaemon(true);
            return t;
        });
        web.setRemoveOnCancelPolicy(true);
        Def h = new Def(HYPIXEL, "Hypixel", "api.hypixel.net");
        h.whats.put("Prism", "Player stats");
        h.where = "API-Key";
        h.testPath = "/v2/punishmentstats";
        defs.put(HYPIXEL, h);
        try {
            load(store.read());
        } catch (IOException e) {
            log.warn("sources: " + e.getMessage());
        }
        web.scheduleWithFixedDelay(this::sync, 1, 1, TimeUnit.SECONDS);
    }

    void close() {
        web.shutdownNow();
        writeState();
    }

    // ------------------------------------------------------------------ declared sources

    /**
     * Sources Prism's built-ins use, and the only hosts each may be declared with: a plugin can't point
     * one of these ids (and the key the player saved for it) anywhere else.
     */
    private static final Map<String, List<String>> KNOWN = new HashMap<>();
    static {
        KNOWN.put("mojang", java.util.Arrays.asList("api.mojang.com"));
        KNOWN.put("prism", java.util.Arrays.asList("bedwars-backend.onrender.com"));
        KNOWN.put("urchin", java.util.Arrays.asList("api.urchin.gg"));
        KNOWN.put("aurora", java.util.Arrays.asList("api.bordic.xyz", "bordic.xyz"));
        KNOWN.put("tricklist", java.util.Arrays.asList("trickapi.duckdns.org"));
        KNOWN.put("xadia", java.util.Arrays.asList("xadia.club"));
        KNOWN.put("zumo", java.util.Arrays.asList("zed.fusion.ac"));
        KNOWN.put("aubrey", java.util.Arrays.asList("crash.rip"));
        KNOWN.put("winstreak", java.util.Arrays.asList("api.winstreak.ws"));
        KNOWN.put("caramel", java.util.Arrays.asList("foo.aurevelle.men"));
        KNOWN.put("antisniper", java.util.Arrays.asList("api.antisniper.net"));
        KNOWN.put("denicker", java.util.Arrays.asList("http://denicker.ignorelist.com:5025"));
        KNOWN.put("bedlify", java.util.Arrays.asList("api.bedlify.xyz"));
        KNOWN.put("shmeado", java.util.Arrays.asList("www.shmeado.club"));
    }

    /** Domains where anyone can have a name: two hosts under one of these aren't one site. */
    private static final Set<String> PUBLIC = new java.util.HashSet<>(java.util.Arrays.asList(
            "duckdns.org", "ignorelist.com", "afraid.org", "mooo.com", "onrender.com", "github.io", "herokuapp.com",
            "pages.dev", "workers.dev", "vercel.app", "netlify.app", "repl.co", "glitch.me", "ngrok.io", "ngrok-free.app",
            "web.app", "firebaseapp.com", "azurewebsites.net", "cloudfront.net", "fly.dev", "railway.app",
            "co.uk", "com.au", "co.nz", "com.br", "co.jp", "no-ip.org", "ddns.net", "hopto.org", "zapto.org"));

    private final class Def {
        final String id, label, host;
        volatile String where, testPath;
        /** The host the test path is on (the plugin that gave it may use another part of the site). */
        volatile String testHost;
        final Set<String> users = new LinkedHashSet<>();   // plugin names, for the page
        /** What each plugin uses it for (plugin name -> what). */
        final Map<String, String> whats = new LinkedHashMap<>();
        volatile Boolean ok;          // last test: null = not tested
        /** Requests running for this source, and the ones waiting their turn (guarded by this Def). */
        int running;
        final java.util.ArrayDeque<Runnable> queue = new java.util.ArrayDeque<>();
        /** Least time between requests ({@link Source#spacing}), the next free turn, and the end of a rest after a 429 (guarded by this Def). */
        long gap, nextAt, restUntil;
        volatile String status = "";

        Def(String id, String label, String host) {
            this.id = id;
            this.label = label;
            this.host = host;
            this.testHost = host;
        }

        /** Every plugin's use, as one line ("Monthly stats, blacklist tags"). Holds the service's lock. */
        String what() {
            List<String> all = new ArrayList<>();
            for (String w : whats.values()) {
                if (w == null || w.isEmpty()) continue;
                String lower = all.isEmpty() ? w : Character.toLowerCase(w.charAt(0)) + w.substring(1);
                boolean had = false;
                for (String a : all) had |= a.equalsIgnoreCase(lower);
                if (!had) all.add(lower);
            }
            return String.join(", ", all);
        }
    }

    /** A URL the player added as a source: its source's id, name and host. */
    static final class CustomUrl {
        final String id, label, host;
        final boolean key;

        private CustomUrl(String id, String label, String host, boolean key) {
            this.id = id;
            this.label = label;
            this.host = host;
            this.key = key;
        }

        /** Checks a URL the player pasted (http or https, a real host); throws with what's wrong. */
        static CustomUrl of(String url) {
            if (url == null) throw new IllegalArgumentException("no URL");
            String u = url.trim(), lower = u.toLowerCase(Locale.ROOT);
            boolean http = lower.startsWith("http://");
            if (!http && !lower.startsWith("https://")) throw new IllegalArgumentException("a URL starts with https://");
            if (u.length() > 300 || u.matches(".*\\s.*")) throw new IllegalArgumentException("that isn't a URL");
            String rest = u.substring(http ? 7 : 8);
            int end = rest.length();
            for (int i = 0; i < rest.length(); i++) if (rest.charAt(i) == '/' || rest.charAt(i) == '?') { end = i; break; }
            String authority = rest.substring(0, end).toLowerCase(Locale.ROOT);
            if (!authority.matches(HOST)) throw new IllegalArgumentException("'" + authority + "' isn't a web address");
            String name = authority.replaceFirst(":[0-9]+$", "");
            String[] parts = name.split("\\.");
            String site = name.matches("[0-9.]+") ? name : parts[Math.max(0, parts.length - 2)];
            String label = Character.toUpperCase(site.charAt(0)) + site.substring(1);
            String id = "my-" + site.replaceAll("[^a-z0-9]", "") + "-" + String.format("%08x", u.hashCode());
            return new CustomUrl(id, label, (http ? "http://" : "") + authority, u.contains(IN_PATH));
        }
    }

    /** One plugin's sources; {@link #close()} when it's disabled. */
    Owned owned(String pluginName) { return new Owned(pluginName); }

    final class Owned implements Sources {
        private final String name;
        private final Set<String> used = new LinkedHashSet<>();
        private volatile boolean closed;

        Owned(String name) { this.name = name; }

        @Override
        public Source source(String id, String label, String what, String host) {
            if (closed) throw new IllegalStateException("plugin is disabled");
            if (id == null || !id.matches(KEY)) throw new IllegalArgumentException("bad source id '" + id + "': use letters, digits, - or _");
            String bare = host != null && host.toLowerCase(Locale.ROOT).startsWith("http://") ? host.substring(7) : host;
            if (bare == null || !bare.matches(HOST)) throw new IllegalArgumentException("bad host '" + host + "'");
            String lower = host.toLowerCase(Locale.ROOT);
            List<String> allowed = KNOWN.get(id);
            if (allowed != null && !allowed.contains(lower)) {
                throw new IllegalArgumentException("source '" + id + "' is Prism's own, on " + String.join(" or ", allowed));
            }
            synchronized (SourceService.this) {
                Def d = defs.get(id);
                if (d == null) {
                    d = new Def(id, label == null || label.isEmpty() ? id : label, allowed != null ? allowed.get(0) : lower);
                    defs.put(id, d);
                } else if (allowed == null && !d.host.equals(lower) && !sameSite(d.host, lower)) {
                    throw new IllegalArgumentException("source '" + id + "' is " + d.host + ", not " + host);
                }
                use(d);
                if (d.whats.put(name, what == null ? "" : what) == null) stateDirty = true;
                return new Handle(d, id.equals(HYPIXEL), lower);
            }
        }

        @Override
        public Source hypixel() {
            synchronized (SourceService.this) {
                Def d = defs.get(HYPIXEL);
                use(d);
                return new Handle(d, true, d.host);
            }
        }

        @Override
        public Source custom(String url, String what) {
            CustomUrl c = CustomUrl.of(url);
            Source s = source(c.id, c.label, what, c.host);
            if (c.key) s.key(IN_PATH);
            return s;
        }

        /** A URL the player took out again: this plugin stops using its source, and it goes once nobody does. */
        void forget(String url) {
            CustomUrl c;
            try {
                c = CustomUrl.of(url);
            } catch (IllegalArgumentException e) {
                return;
            }
            synchronized (SourceService.this) {
                Def d = defs.get(c.id);
                if (d == null || !used.remove(c.id)) return;
                d.users.remove(name);
                d.whats.remove(name);
                if (d.users.isEmpty()) defs.remove(c.id);
                stateDirty = true;
            }
        }

        private void use(Def d) {
            if (used.add(d.id) && d.users.add(name)) stateDirty = true;
        }

        void close() {
            closed = true;
            synchronized (SourceService.this) {
                for (String id : used) {
                    Def d = defs.get(id);
                    if (d != null && d.users.remove(name)) stateDirty = true;
                    if (d != null && !id.equals(HYPIXEL)) d.whats.remove(name);
                }
            }
        }
    }

    /** What a plugin holds. Hypixel's own settings (key header, test) can't be changed by plugins. */
    private final class Handle implements Source {
        final Def d;
        final boolean fixed;
        /** This plugin's host: the source's, or another part of the same site (api.example.com). */
        final String host;
        volatile boolean optional;

        Handle(Def d, boolean fixed, String host) {
            this.d = d;
            this.fixed = fixed;
            this.host = host;
        }

        @Override public String id() { return d.id; }
        @Override public String label() { return d.label; }

        @Override
        public Source key(String where) {
            if (where == null || where.isEmpty() || where.equals("?")) throw new IllegalArgumentException("say where the key goes");
            if (!fixed && d.where == null) {
                d.where = where;
                markState();
            }
            return this;
        }

        @Override
        public Source test(String path) {
            if (path == null || !path.startsWith("/")) throw new IllegalArgumentException("a test path starts with /");
            if (!fixed && d.testPath == null) {
                d.testPath = path;
                d.testHost = host;
                markState();
            }
            return this;
        }

        @Override
        public Source optionalKey() {
            optional = true;
            return this;
        }

        @Override
        public Source spacing(long ms) {
            synchronized (d) {
                d.gap = Math.max(d.gap, ms);
            }
            return this;
        }

        @Override
        public long turnIn() {
            synchronized (d) {
                return Math.max(0, Math.max(d.nextAt, d.restUntil) - System.currentTimeMillis());
            }
        }

        @Override public boolean enabled() { return isEnabled(d.id); }
        @Override public boolean hasKey() { return d.where == null || storedKey(d.id) != null; }
        @Override public boolean usable() { return enabled() && (optional || hasKey()); }
        @Override public boolean keyRefused() { return keyRefusedNow(d); }
        @Override public CompletableFuture<Reply> get(String path) {
            if (fixed && path != null && path.startsWith(SHARED_PATH)) return sharedGet(this, path);
            return ask(d, host, optional, "GET", path, null, false);
        }
        @Override public CompletableFuture<Reply> post(String path, String body) {
            return ask(d, host, optional, "POST", path, body == null ? "" : body, false);
        }
    }

    /** Hypixel player lookups are shared by every plugin for a while: asking again costs no request. */
    private static final String SHARED_PATH = "/v2/player?uuid=";
    private static final long SHARED_MS = 60_000L;   // only so near-simultaneous asks share one request
    private final Map<String, Object[]> shared = new LinkedHashMap<String, Object[]>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Object[]> e) { return size() > 64; }
    };

    private CompletableFuture<Reply> sharedGet(Handle h, String path) {
        long now = System.currentTimeMillis();
        CompletableFuture<Reply> f;
        synchronized (this) {
            Object[] had = shared.get(path);   // {future, asked at}
            if (had != null && now - (Long) had[1] < SHARED_MS) {
                @SuppressWarnings("unchecked") CompletableFuture<Reply> old = (CompletableFuture<Reply>) had[0];
                return old;
            }
            f = ask(h.d, h.host, false, "GET", path, null, false);
            shared.values().removeIf(e -> now - (Long) e[1] >= SHARED_MS);   // whole replies are big: don't keep old ones
            shared.put(path, new Object[] {f, now});
        }
        f.thenAccept(r -> {
            if (r.status() == 200) return;
            synchronized (SourceService.this) {   // failures aren't kept: the next ask tries again
                Object[] had = shared.get(path);
                if (had != null && had[0] == f) shared.remove(path);
            }
        });
        return f;
    }

    private synchronized void markState() { stateDirty = true; }

    synchronized boolean isEnabled(String id) { return !off.contains(id); }

    private synchronized String storedKey(String id) { return keys.get(id); }

    // ------------------------------------------------------------------ requests

    private static final class Answer implements Reply {
        final int status;
        final String body, error;
        final Map<String, List<String>> headers;

        Answer(int status, String body, Map<String, List<String>> headers, String error) {
            this.status = status;
            this.body = body;
            this.headers = headers;
            this.error = error;
        }

        static Answer refused(String why) { return new Answer(0, "", Collections.<String, List<String>>emptyMap(), why); }

        @Override public int status() { return status; }
        @Override public String body() { return body; }
        @Override public String error() { return error; }

        @Override
        public String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) return e.getValue().get(0);
            }
            return null;
        }
    }

    /**
     * Two hosts of one site: one is the other or a part of it (bordic.xyz, api.bordic.xyz), with the same
     * scheme and port, and the shorter isn't a domain anyone can have a name under (x.duckdns.org).
     */
    static boolean sameSite(String a, String b) {
        String[] x = split(a), y = split(b);
        if (!x[0].equals(y[0]) || !x[2].equals(y[2])) return false;
        String shorter = x[1].length() <= y[1].length() ? x[1] : y[1], longer = shorter == x[1] ? y[1] : x[1];
        if (!(longer.equals(shorter) || longer.endsWith("." + shorter))) return false;
        return shorter.indexOf('.') > 0 && !PUBLIC.contains(shorter);
    }

    /** {scheme, name, port}. */
    private static String[] split(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        String scheme = h.startsWith("http://") ? "http" : "https";
        if (scheme.equals("http")) h = h.substring(7);
        int colon = h.indexOf(':');
        return new String[] {scheme, colon < 0 ? h : h.substring(0, colon), colon < 0 ? "" : h.substring(colon)};
    }

    private CompletableFuture<Reply> ask(Def d, String method, String path, String body, boolean testing) {
        return ask(d, d.host, false, method, path, body, testing);
    }

    private CompletableFuture<Reply> ask(Def d, String hostName, boolean optional, String method, String path, String body, boolean testing) {
        CompletableFuture<Reply> f = new CompletableFuture<>();
        if (path == null || !path.startsWith("/")) {
            f.complete(Answer.refused("bad path"));
            return f;
        }
        long delay = 0;
        synchronized (d) {
            long now = System.currentTimeMillis();
            if (!testing && now < d.restUntil) {   // told "too many requests": asking again only makes it longer
                f.complete(Answer.refused("rate limited"));
                return f;
            }
            if (d.gap > 0) {   // every plugin's requests take turns
                long slot = Math.max(now, d.nextAt);
                d.nextAt = slot + d.gap;
                delay = slot - now;
            }
        }
        try {
            Runnable job = () -> submit(d, () -> f.complete(request(d, hostName, optional, method, path, body, testing)));
            if (delay > 0) web.schedule(job, delay, TimeUnit.MILLISECONDS);
            else job.run();
        } catch (RuntimeException stopping) {
            f.complete(Answer.refused("Prism is stopping"));
        }
        return f;
    }

    /** At most this many requests per source at once, so one slow or dead API can't hold every web thread. */
    private static final int PER_SOURCE = 3;

    private void submit(Def d, Runnable job) {
        synchronized (d) {
            if (d.running >= PER_SOURCE) {
                d.queue.add(job);
                return;
            }
            d.running++;
        }
        web.execute(turn(d, job));
    }

    private Runnable turn(Def d, Runnable job) {
        return () -> {
            try {
                job.run();
            } finally {
                Runnable next;
                synchronized (d) {
                    next = d.queue.poll();
                    if (next == null) d.running--;
                }
                if (next != null) {
                    try {
                        web.execute(turn(d, next));
                    } catch (RuntimeException stopping) {   // shutting down: nothing more runs
                        synchronized (d) {
                            d.running--;
                        }
                    }
                }
            }
        };
    }

    private Reply request(Def d, String hostName, boolean optional, String method, String path, String body, boolean testing) {
        if (!testing) synchronized (d) {   // a 429 came in while this one waited its turn
            if (System.currentTimeMillis() < d.restUntil) return Answer.refused("rate limited");
        }
        if (!testing && !isEnabled(d.id)) return Answer.refused("turned off");
        String key = null;
        if (d.where != null) {
            String stored = storedKey(d.id);
            if (stored == null && !optional) return Answer.refused("no key");
            key = stored == null ? null : reveal(stored);
            if (stored != null && key == null) return Answer.refused("can't read the key: paste it again");
        }
        boolean hypixel = d.id.equals(HYPIXEL);
        if (hypixel && !testing) {
            String why = hypixelBlocked();
            if (why != null) return Answer.refused(why);
        }
        boolean plain = hostName.startsWith("http://");   // an API with no https: the key goes unencrypted
        String bare = plain ? hostName.substring(7) : hostName;
        String host = STAND_IN.getOrDefault(bare, bare);
        String url = (plain || PLAIN_HTTP.contains(host) ? "http://" : "https://") + host + path;
        String header = null, part = null;
        if (d.where != null && d.where.equals(IN_PATH)) {   // the key is part of the address (/api/{key}/...)
            if (key == null) return Answer.refused("no key");
            part = fromLink(key, bare, path);
            if (part == null) return Answer.refused("the key is a link to another page");
            path = path.replace(IN_PATH, encodePath(part));
            url = (plain || PLAIN_HTTP.contains(host) ? "http://" : "https://") + host + path;
        } else if (key != null) {
            if (d.where.startsWith("?")) {
                url += (path.indexOf('?') >= 0 ? "&" : "?") + d.where.substring(1) + "=" + encode(key);
            } else {
                header = d.where;
            }
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection && Tls.factory() != null) {
                ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(Tls.factory());
            }
            c.setConnectTimeout(6_000);
            c.setReadTimeout(10_000);
            c.setInstanceFollowRedirects(false);   // the key never goes to another host
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", "Prism/" + Prism.VERSION);
            c.setRequestProperty("Accept", "application/json");
            if (header != null) c.setRequestProperty(header, key);
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int status = c.getResponseCode();
            String text = read(status >= 400 ? c.getErrorStream() : c.getInputStream());
            Answer a = new Answer(status, text, c.getHeaderFields(), "");
            if (hypixel) hypixelSeen(a);
            else if (status == 429) blockOther(d, a);
            else if (!testing && (status < 400 || status == 404)) answered(d);
            return a;
        } catch (SocketTimeoutException e) {
            return Answer.refused("timed out");
        } catch (IOException | RuntimeException e) {
            String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (key != null) {   // never log or show the key
                m = m.replace(key, "***").replace(encode(key), "***");
                if (part != null && !part.isEmpty()) m = m.replace(encodePath(part), "***").replace(part, "***");
            }
            return Answer.refused(m);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            for (int n; (n = s.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BODY) throw new IOException("the answer is too big");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /**
     * A key pasted as a whole link on the source's site (a Discord webhook link for
     * {@code /api/webhooks/{key}}) stands for the part of the link where {key} is; any other key is
     * itself. Null when the link is to another site or another page.
     */
    static String fromLink(String key, String host, String path) {
        if (!key.regionMatches(true, 0, "https://", 0, 8) && !key.regionMatches(true, 0, "http://", 0, 7)) return key;
        java.net.URL link;
        try {
            link = new URL(key);
        } catch (java.net.MalformedURLException e) {
            return null;
        }
        String site = host.replaceFirst(":\\d+$", "").toLowerCase(java.util.Locale.ROOT), there = link.getHost().toLowerCase(java.util.Locale.ROOT);
        if (!lastTwo(there).equals(lastTwo(site))) return null;
        String before = path.substring(0, path.indexOf(IN_PATH)), after = path.substring(path.indexOf(IN_PATH) + IN_PATH.length());
        if (after.indexOf('?') >= 0) after = after.substring(0, after.indexOf('?'));
        String p = link.getPath();
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (!p.startsWith(before) || !p.endsWith(after) || p.length() <= before.length() + after.length()) return null;
        return p.substring(before.length(), p.length() - after.length());
    }

    private static String lastTwo(String host) {
        String[] parts = host.split("\\.");
        return parts.length < 2 ? host : parts[parts.length - 2] + "." + parts[parts.length - 1];
    }

    /** Each part between slashes encoded, the slashes kept (a key from a link can span several). */
    private static String encodePath(String s) {
        String[] parts = s.split("/", -1);
        for (int i = 0; i < parts.length; i++) parts[i] = encode(parts[i]);
        return String.join("/", parts);
    }

    private static String encode(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Null when Hypixel may be asked, else why not. */
    private synchronized String hypixelBlocked() {
        long now = System.currentTimeMillis();
        if (now < hyBlockedUntil) return "rate limited";
        if (hyRemaining >= 0 && now < hyResetAt && hyRemaining <= HYPIXEL_FLOOR) return "rate limited";
        Def d = defs.get(HYPIXEL);
        if (Boolean.FALSE.equals(d.ok) && "key refused".equals(d.status)) return "key refused";
        return null;
    }

    private void hypixelSeen(Answer a) {
        long now = System.currentTimeMillis();
        synchronized (this) {
            Integer left = number(a.header("RateLimit-Remaining")), reset = number(a.header("RateLimit-Reset"));
            if (left != null) hyRemaining = left;
            if (reset != null) hyResetAt = now + reset * 1000L;
            if (a.status == 429) hyBlockedUntil = now + (reset != null ? reset : 60) * 1000L;
        }
        if (a.status == 403) setStatus(defs(HYPIXEL), false, "key refused");
    }

    private static final long REST_MS = 60_000;
    private static final java.util.regex.Pattern REMAINING_MS = java.util.regex.Pattern.compile("\"timeRemainingMs\"\\s*:\\s*(\\d{1,9})");
    private static final java.util.regex.Pattern RETRY_AFTER = java.util.regex.Pattern.compile("\"retry_after\"\\s*:\\s*(\\d{1,6}(?:\\.\\d{1,6})?)");

    /**
     * A 429: the source rests as long as it says (Retry-After in seconds, TrickAPI's timeRemainingMs, or Discord's
     * retry_after in seconds), else a minute.
     */
    private void blockOther(Def d, Answer a) {
        long ms = restMs(a.header("Retry-After"), a.body);
        synchronized (d) {
            d.restUntil = Math.max(d.restUntil, System.currentTimeMillis() + ms);
        }
        setStatus(d, false, "rate limited");
    }

    /** How long a 429 says to wait, between 1 s and 15 min. */
    static long restMs(String retryAfter, String body) {
        Long ms = seconds(retryAfter);
        String b = body == null ? "" : body;
        if (ms == null) {
            java.util.regex.Matcher m = REMAINING_MS.matcher(b);
            if (m.find()) ms = Long.parseLong(m.group(1));
        }
        if (ms == null) {
            java.util.regex.Matcher m = RETRY_AFTER.matcher(b);
            if (m.find()) ms = seconds(m.group(1));
        }
        if (ms == null) ms = REST_MS;
        return Math.min(Math.max(ms, 1_000), 15 * 60_000L);
    }

    /** "2" or "0.4" seconds, as ms rounded up; null when it isn't a number. */
    private static Long seconds(String s) {
        if (s == null) return null;
        try {
            double v = Double.parseDouble(s.trim());
            if (Double.isNaN(v) || v < 0 || v > 86_400) return null;
            return (long) Math.ceil(v * 1000);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A request went through: a "rate limited" from earlier is over. */
    private void answered(Def d) {
        if (Boolean.FALSE.equals(d.ok) && d.status.startsWith("rate limited")) setStatus(d, true, "works");
    }

    private synchronized Def defs(String id) { return defs.get(id); }

    private static Integer number(String s) {
        if (s == null) return null;
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ keys

    /** Saves a key typed or pasted by the player (empty removes it), then tests it. */
    void setKey(String id, String key) {
        String k = key == null ? "" : key.trim();
        synchronized (this) {
            if (k.isEmpty()) keys.remove(id);
            else {
                String stored = hide(k);
                if (stored == null) {
                    Def d = defs.get(id);
                    if (d != null) {
                        d.ok = false;
                        d.status = "can't save keys: restart the game";
                    }
                    stateDirty = true;
                    return;
                }
                keys.put(id, stored);
            }
            Def d = defs.get(id);
            if (d != null) {
                d.ok = null;
                d.status = "";
            }
            if (id.equals(HYPIXEL)) hyBlockedUntil = 0;
            stateDirty = true;
        }
        save();
        if (!k.isEmpty()) test(id);
    }

    void setEnabled(String id, boolean on) {
        synchronized (this) {
            if (on ? !off.remove(id) : !off.add(id)) return;
            stateDirty = true;
        }
        save();
    }

    /** Checks one key with its test path; the result shows on the page. */
    void test(String id) {
        Def d = defs(id);
        if (d == null) return;
        if (d.where != null && storedKey(id) == null) {
            setStatus(d, null, "");
            return;
        }
        if (d.testPath == null) {
            setStatus(d, null, "no test");
            return;
        }
        setStatus(d, null, "testing…");
        ask(d, d.testHost, false, "GET", d.testPath, null, true).thenAccept(r -> {
            if (r.ok()) {
                synchronized (d) {
                    d.restUntil = 0;
                }
                setStatus(d, true, "works");
            }
            else if (r.status() == 401 || r.status() == 403) setStatus(d, false, "key refused");
            else if (r.status() == 429) setStatus(d, false, "rate limited");
            else if (r.status() != 0) setStatus(d, false, "answered " + r.status());
            else setStatus(d, false, r.error());
        });
    }

    void testAll() {
        for (String id : ids()) test(id);
    }

    private synchronized List<String> ids() {
        List<String> out = new ArrayList<>();
        for (Def d : defs.values()) if (shown(d)) out.add(d.id);
        return out;
    }

    /** On the page: used by a running plugin, or holding a saved key. */
    private boolean shown(Def d) { return !d.users.isEmpty() || keys.containsKey(d.id); }

    private synchronized boolean keyRefusedNow(Def d) {
        return d.where != null && Boolean.FALSE.equals(d.ok) && "key refused".equals(d.status) && storedKey(d.id) != null;
    }

    private void setStatus(Def d, Boolean ok, String status) {
        synchronized (this) {
            d.ok = ok;
            d.status = status == null ? "" : status;
            stateDirty = true;
        }
    }

    /** "dpapi:<base64>" on Windows (only this Windows user can read it), "plain:<base64>" elsewhere. */
    private String hide(String key) {
        byte[] raw = key.getBytes(StandardCharsets.UTF_8);
        if (!windows) return "plain:" + Base64.getEncoder().encodeToString(raw);
        byte[] enc = Native.crypt(raw, true);
        return enc == null ? null : "dpapi:" + Base64.getEncoder().encodeToString(enc);
    }

    private static String reveal(String stored) {
        try {
            if (stored.startsWith("plain:")) return new String(Base64.getDecoder().decode(stored.substring(6)), StandardCharsets.UTF_8);
            if (stored.startsWith("dpapi:")) {
                byte[] dec = Native.crypt(Base64.getDecoder().decode(stored.substring(6)), false);
                return dec == null ? null : new String(dec, StandardCharsets.UTF_8);
            }
        } catch (IllegalArgumentException ignored) {   // bad base64
        }
        return null;
    }

    // ------------------------------------------------------------------ files

    private synchronized void load(Map<String, Object> m) {
        keys.clear();
        off.clear();
        extra.clear();
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equals("keys") && e.getValue() instanceof Map) {
                for (Map.Entry<?, ?> k : ((Map<?, ?>) e.getValue()).entrySet()) {
                    if (k.getValue() instanceof String && String.valueOf(k.getKey()).matches(KEY)) keys.put(String.valueOf(k.getKey()), (String) k.getValue());
                }
            } else if (e.getKey().equals("off") && e.getValue() instanceof List) {
                for (Object o : (List<?>) e.getValue()) off.add(String.valueOf(o));
            } else {
                extra.put(e.getKey(), e.getValue());
            }
        }
        stateDirty = true;
    }

    private void save() {
        Map<String, Object> m;
        synchronized (this) {
            m = new LinkedHashMap<>(extra);
            m.put("keys", new LinkedHashMap<String, Object>(keys));
            m.put("off", new ArrayList<Object>(off));
        }
        try {
            store.write(m);
        } catch (IOException e) {
            log.error("can't save keys", e);
        }
    }

    /** Every second: picks up the app's edits, and writes the page's state when it changed. */
    private void sync() {
        try {
            Map<String, Object> fresh = store.readIfChanged();
            if (fresh != null) {
                Map<String, String> before;
                synchronized (this) {
                    before = new HashMap<>(keys);
                }
                load(fresh);
                for (String id : ids()) {   // a key the app changed: test it
                    String now = storedKey(id);
                    if (now != null && !now.equals(before.get(id))) test(id);
                }
            }
        } catch (IOException e) {
            log.warn("sources: " + e.getMessage());
        }
        synchronized (this) {
            if (!stateDirty) return;
            stateDirty = false;
        }
        writeState();
    }

    private void writeState() {
        List<Object> list = new ArrayList<>();
        synchronized (this) {
            for (Def d : ordered()) {
                if (!shown(d)) continue;
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("id", d.id);
                s.put("label", d.label);
                s.put("what", d.what());
                s.put("whats", new LinkedHashMap<String, Object>(d.whats));
                s.put("host", d.host);
                s.put("needsKey", d.where != null);
                s.put("hasKey", keys.containsKey(d.id));
                s.put("enabled", !off.contains(d.id));
                s.put("canTest", d.testPath != null);
                s.put("users", new ArrayList<Object>(d.users));
                s.put("ok", d.ok);
                s.put("status", d.status);
                list.add(s);
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("sources", list);
        try {
            stateFile.write(root);
        } catch (IOException e) {
            synchronized (this) {
                stateDirty = true;
            }
        }
    }

    /** From the app: {@code test} or {@code test.<id>}. */
    void action(String name) {
        if (name.equals("test")) testAll();
        else if (name.startsWith("test.")) test(name.substring(5));
    }

    // ------------------------------------------------------------------ the menu's page

    /** Hypixel and Mojang first (most plugins use them), then the rest as plugins added them. */
    private List<Def> ordered() {
        List<Def> out = new ArrayList<>(defs.values());
        out.sort((a, b) -> Integer.compare(rank(a.id), rank(b.id)));
        return out;
    }

    private static int rank(String id) { return HYPIXEL.equals(id) ? 0 : "mojang".equals(id) ? 1 : 2; }

    /** The rows of the Sources and keys page. */
    List<MenuModel.SourceRow> rows() {
        List<MenuModel.SourceRow> out = new ArrayList<>();
        synchronized (this) {
            for (Def d : ordered()) {
                if (!shown(d)) continue;
                out.add(new MenuModel.SourceRow(d.id, d.label, d.what(), d.host, d.where != null, keys.containsKey(d.id),
                        !off.contains(d.id), d.testPath != null, d.ok, d.status, String.join(", ", d.users),
                        new LinkedHashMap<>(d.whats)));
            }
        }
        return out;
    }
}
