package prism.builtin.nicks;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.Scheduler;
import prism.api.json.Json;
import prism.api.source.Reply;
import prism.api.source.Source;

/**
 * Nick databases that answer "who used this nick": Denicker, Bedlify, TrickAPI and the player's own
 * sources. Each is asked at once; the newest record any of them has names the nick.
 */
final class NickLists {
    /** One list's answer: the real name (null for none) and when it was seen (ms, 0 when it doesn't say). */
    static final class Found {
        final String real, source;
        final long at;
        /** False when the list couldn't say (off, no key, an error, out of time): the nick is asked again later. */
        final boolean answered;
        /** Not asked only because its turn was taken (TrickAPI): asking again in a few seconds helps. */
        boolean soon;

        Found(String real, String source, long at, boolean answered) {
            this.real = real;
            this.source = source;
            this.at = at;
            this.answered = answered;
        }

        static Found none(String source, boolean answered) { return new Found(null, source, 0, answered); }
    }

    /** One question to one list, started by {@link #all}, and how long it may take. */
    static final class Ask {
        final Supplier<CompletableFuture<Found>> run;
        final long timeout;

        Ask(Supplier<CompletableFuture<Found>> run, long timeout) {
            this.run = run;
            this.timeout = timeout;
        }
    }

    /** A list gets this long to answer. */
    private static final long WAIT = 6000;
    /** TrickAPI's level 1 keys allow one request per 10 seconds (and 30 per 5 minutes). */
    static final long TRICK_GAP = 10_500;
    /** A key without access to nick lookups (403) isn't asked again for this long. */
    private static final long NO_ACCESS = 6 * 60 * 60_000L;
    /** A nick a list couldn't say about is asked again after this long. */
    static final long AGAIN = 11_000;
    /** After a "too many requests", a list rests this long (or as long as it says). */
    private static final long REST = 60_000;

    private final Source denicker, bedlify, trick;
    private final BooleanSupplier denickerOn, bedlifyOn, trickOn;
    private final Supplier<List<Custom>> customs;
    private final Logger log;
    private long bedlifyRest, trickRest;
    private boolean toldNoAccess;

    /** A source the player added: asked at its URL's path with {nick} filled in. */
    static final class Custom {
        final Source source;
        final String path;

        Custom(Source source, String path) {
            this.source = source;
            this.path = path;
        }
    }

    NickLists(Source denicker, BooleanSupplier denickerOn, Source bedlify, BooleanSupplier bedlifyOn, Source trick,
              BooleanSupplier trickOn, Supplier<List<Custom>> customs, Logger log) {
        this.denicker = denicker;
        this.denickerOn = denickerOn;
        this.bedlify = bedlify;
        this.bedlifyOn = bedlifyOn;
        this.trick = trick;
        this.trickOn = trickOn;
        this.customs = customs;
        this.log = log;
    }

    /** The questions to ask about {@code nick}: one per list that's on and has a key. */
    synchronized List<Ask> asks(String nick) { return asks(nick, false); }

    /** The same, or with {@code trickOnly} just TrickAPI (a retry once its turn is free). */
    synchronized List<Ask> asks(String nick, boolean trickOnly) {
        List<Ask> asks = new ArrayList<>();
        String n = enc(nick);
        long now = System.currentTimeMillis();
        if (!trickOnly && denickerOn.getAsBoolean() && denicker.usable())
            asks.add(new Ask(() -> denicker.get("/nick?sources=GAME&nick=" + n).thenApply(r -> denicker(r, nick)), WAIT));
        if (!trickOnly && bedlifyOn.getAsBoolean() && bedlify.usable()) {
            if (now >= bedlifyRest) asks.add(new Ask(() -> bedlify.get("/nick?nick=" + n + "&limit=50").thenApply(r -> bedlify(r, nick)), WAIT));
            else asks.add(notNow("Bedlify", false));
        }
        if (trickOn.getAsBoolean() && trick.usable()) {
            long wait = trick.turnIn();   // the key's turns are shared with Blacklist Tags' Tricklist
            if (now >= trickRest && wait <= TRICK_GAP) {   // one nick may wait for the next turn; more are asked again later
                CompletableFuture<Reply> asked = trick.get("/api/findnick?search=" + n);   // takes the turn now
                asks.add(new Ask(() -> asked.thenApply(r -> trick(r, nick)), wait + WAIT));
            } else {
                asks.add(notNow("TrickAPI", now >= trickRest && wait <= 2 * TRICK_GAP));   // a longer wait is a rest, not a taken turn
            }
        }
        if (trickOnly) return asks;
        for (Custom c : customs.get()) {
            if (!c.source.usable()) continue;
            String path = c.path.replace("{nick}", n);
            asks.add(new Ask(() -> c.source.get(path).thenApply(r -> custom(r, nick, c.source.label())), WAIT));
        }
        return asks;
    }

    /** A list that can't be asked right now: resting after "too many requests", or (soon) its turn is taken. */
    private static Ask notNow(String source, boolean soon) {
        Found f = Found.none(source, false);
        f.soon = soon;
        return new Ask(() -> CompletableFuture.completedFuture(f), WAIT);
    }

    private Scheduler scheduler;

    void scheduler(Scheduler s) { scheduler = s; }

    /** Asks every list; completes once each answered or ran out of time. */
    static CompletableFuture<List<Found>> all(List<Ask> asks, Scheduler scheduler) {
        List<CompletableFuture<Found>> all = new ArrayList<>();
        for (Ask a : asks) {
            CompletableFuture<Found> f = new CompletableFuture<>();
            CompletableFuture<Found> asked;
            try {
                asked = a.run.get();
            } catch (RuntimeException e) {
                asked = CompletableFuture.completedFuture(Found.none("?", false));
            }
            asked.whenComplete((v, e) -> f.complete(e != null || v == null ? Found.none("?", false) : v));
            scheduler.later(a.timeout, () -> f.complete(Found.none("?", false)));
            all.add(f);
        }
        return CompletableFuture.allOf(all.toArray(new CompletableFuture[0])).thenApply(v -> {
            List<Found> out = new ArrayList<>();
            for (CompletableFuture<Found> f : all) out.add(f.join());
            return out;
        });
    }

    /** The newest record (one without a time counts as oldest); null when nobody knew. */
    static Found newest(List<Found> found) {
        Found best = null;
        for (Found f : found) if (f.real != null && (best == null || f.at > best.at)) best = f;
        return best;
    }

    // ------------------------------------------------------------------ answers

    private Found denicker(Reply r, String nick) {
        if (r.status() == 404) return Found.none("Denicker", true);
        if (!r.ok()) return failed("Denicker", r);
        try {
            Object list = Json.at(Json.parse(r.body()), "nicks");
            return newestIn(list, nick, "Denicker", "username", "updated");
        } catch (RuntimeException e) {
            log.warn("Denicker sent an answer that couldn't be read");
            return Found.none("Denicker", false);
        }
    }

    private Found bedlify(Reply r, String nick) {
        if (r.status() == 429) bedlifyRest = System.currentTimeMillis() + rest(r);
        if (r.status() == 404) return Found.none("Bedlify", true);
        if (!r.ok()) return failed("Bedlify", r);
        try {
            Object list = Json.at(Json.parse(r.body()), "results");
            return newestIn(list, nick, "Bedlify", "name", "timestamp");
        } catch (RuntimeException e) {
            log.warn("Bedlify sent an answer that couldn't be read");
            return Found.none("Bedlify", false);
        }
    }

    private Found trick(Reply r, String nick) {
        if (r.status() == 429) trickRest = System.currentTimeMillis() + rest(r);
        if (r.status() == 403) {   // the key works, but not for nick lookups (findnick needs its own access)
            synchronized (this) {
                trickRest = System.currentTimeMillis() + NO_ACCESS;
                if (!toldNoAccess) log.info("TrickAPI: this key has no access to nick lookups");
                toldNoAccess = true;
            }
            return Found.none("TrickAPI", false);
        }
        if (r.status() == 404) return Found.none("TrickAPI", true);   // "no denick records found"
        if (!r.ok()) return failed("TrickAPI", r);
        try {
            Object list = Json.at(Json.parse(r.body()), "data");
            return newestIn(list, nick, "TrickAPI", "realIGN", "timestamp");
        } catch (RuntimeException e) {
            log.warn("TrickAPI sent an answer that couldn't be read");
            return Found.none("TrickAPI", false);
        }
    }

    /** A source the player added: whatever shape its answer has, a real name next to the nick (and a time) is looked for. */
    private Found custom(Reply r, String nick, String label) {
        if (r.status() == 404) return Found.none(label, true);
        if (!r.ok()) return failed(label, r);
        try {
            List<Map<?, ?>> records = new ArrayList<>();
            collect(Json.parse(r.body()), records, 0);
            Found best = null;
            for (Map<?, ?> m : records) {
                String real = firstName(m, nick);
                if (real == null) continue;
                Found f = new Found(real, label, time(m, TIMES), true);
                if (best == null || f.at > best.at) best = f;
            }
            return best != null ? best : Found.none(label, true);
        } catch (RuntimeException e) {
            log.warn(label + " sent an answer that couldn't be read");
            return Found.none(label, false);
        }
    }

    private static final String[] NAMES = {"username", "realIGN", "realName", "real", "ign", "name", "player", "displayname"};
    private static final String[] TIMES = {"updated", "timestamp", "time", "last", "lastSeen", "seen", "date"};

    private static void collect(Object o, List<Map<?, ?>> out, int depth) {
        if (depth > 4 || out.size() > 200) return;
        if (o instanceof Map) {
            out.add((Map<?, ?>) o);
            for (Object v : ((Map<?, ?>) o).values()) if (v instanceof Map || v instanceof List) collect(v, out, depth + 1);
        } else if (o instanceof List) {
            for (Object v : (List<?>) o) collect(v, out, depth + 1);
        }
    }

    /** A name field that holds a player name other than the nick itself. */
    private static String firstName(Map<?, ?> m, String nick) {
        for (String k : NAMES) {
            Object v = m.get(k);
            if (v instanceof String && ((String) v).matches("\\w{1,16}") && !((String) v).equalsIgnoreCase(nick)) return (String) v;
        }
        return null;
    }

    /** The records in {@code list} for this nick: the newest one's {@code realKey}. */
    private static Found newestIn(Object list, String nick, String source, String realKey, String timeKey) {
        if (!(list instanceof List)) return Found.none(source, true);
        Found best = null;
        for (Object o : (List<?>) list) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Object recNick = m.get("nick");
            if (recNick instanceof String && !((String) recNick).equalsIgnoreCase(nick)) continue;
            Object real = m.get(realKey);
            if (!(real instanceof String) || !((String) real).matches("\\w{1,16}")) continue;
            Found f = new Found((String) real, source, time(m, timeKey), true);
            if (best == null || f.at > best.at) best = f;
        }
        return best != null ? best : Found.none(source, true);
    }

    /** A time in ms from seconds or ms. */
    private static long time(Map<?, ?> m, String... keys) {
        for (String k : keys) {
            Object v = m.get(k);
            if (v instanceof Number) {
                double d = ((Number) v).doubleValue();
                if (d <= 0) continue;
                return (long) (d < 1e11 ? d * 1000 : d);
            }
        }
        return 0;
    }

    private Found failed(String source, Reply r) {
        if (r.status() != 0 || !r.error().isEmpty()) log.info(source + ": " + (r.error().isEmpty() ? "HTTP " + r.status() : r.error()));
        return Found.none(source, false);
    }

    private static long rest(Reply r) {
        try {
            String after = r.header("Retry-After");
            if (after != null) return Math.max(1, Math.min(600, Long.parseLong(after.trim()))) * 1000;
        } catch (RuntimeException ignored) {
            // not a number of seconds
        }
        return REST;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
