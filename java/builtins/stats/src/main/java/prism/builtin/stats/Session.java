package prism.builtin.stats;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.PluginContext;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ConnectEvent;
import prism.api.event.DisconnectEvent;
import prism.api.event.LocationEvent;
import prism.api.event.TitleEvent;
import prism.api.hypixel.Location;
import prism.api.json.Json;

/**
 * Your Bed Wars and Duels games this session, counted from chat and titles (no requests: most
 * players have their API off). A session starts when you join a server and ends when you leave,
 * unless you're back within 5 minutes; Reset starts a new one. Kept on disk, so a restart within
 * those 5 minutes carries on.
 */
final class Session {
    static final long GRACE_MS = 5 * 60_000;
    /** Bed Wars says this when a game starts (after the pregame lobby). */
    static final String BW_START = "Protect your bed and destroy the enemy beds.";
    /** A Duels game left without a result counts as a loss once it ran this long (before, it was likely a dodge). */
    static final long DUEL_PLAYED_MS = 30_000;
    private static final Pattern FIRST = Pattern.compile("^([A-Za-z0-9_]{1,16}) .*[.!]$");
    private static final Pattern NOT_A_KILL = Pattern.compile("^\\S+ (disconnected|reconnected|was kicked|has joined|has quit|joined|left)\\b");
    private static final Pattern DEATH_WORDS = Pattern.compile("^\\S+ (was|fell|slipped|got|died|burned|tried|walked|hit the ground|didn't|withered|blew up|starved|drowned|suffocated|went|froze|stumbled)\\b");

    /** One game you played. */
    static final class Game {
        String kind, mode, map, result;
        long at, end;
        int kills, deaths, finals, finalDeaths, beds, bedsLost;
        boolean started;

        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", kind);
            m.put("mode", mode);
            m.put("map", map);
            m.put("result", result);
            m.put("at", at);
            m.put("end", end);
            m.put("kills", (long) kills);
            m.put("deaths", (long) deaths);
            m.put("finals", (long) finals);
            m.put("finalDeaths", (long) finalDeaths);
            m.put("beds", (long) beds);
            m.put("bedsLost", (long) bedsLost);
            return m;
        }

        static Game of(Object o) {
            Game g = new Game();
            g.kind = Json.str(o, "kind");
            g.mode = Json.str(o, "mode");
            g.map = Json.str(o, "map");
            g.result = Json.str(o, "result");
            g.at = Json.num(o, "at", 0).longValue();
            g.end = Json.num(o, "end", 0).longValue();
            g.kills = Json.num(o, "kills", 0).intValue();
            g.deaths = Json.num(o, "deaths", 0).intValue();
            g.finals = Json.num(o, "finals", 0).intValue();
            g.finalDeaths = Json.num(o, "finalDeaths", 0).intValue();
            g.beds = Json.num(o, "beds", 0).intValue();
            g.bedsLost = Json.num(o, "bedsLost", 0).intValue();
            g.started = true;
            return g;
        }

        boolean won() { return "win".equals(result); }
    }

    private final PluginContext ctx;
    private final Path file;
    private final StatsPlugin stats;
    private long started, lastOnline;
    private boolean online;
    private final List<Game> games = new ArrayList<>();
    private Game current;

    Session(StatsPlugin stats) {
        this.stats = stats;
        this.ctx = stats.ctx();
        this.file = ctx.dataFolder().resolve("session.json");
        load();
        ctx.events().on(ConnectEvent.class, e -> ctx.scheduler().runOnClientThread(this::joined));
        ctx.events().on(DisconnectEvent.class, e -> ctx.scheduler().runOnClientThread(this::left));
        ctx.events().on(LocationEvent.class, e -> moved(e.location()));
        ctx.events().on(ChatReceiveEvent.class, this::chat);
        ctx.events().on(TitleEvent.class, this::title);
        // while online, note the time now and then: a crash still ends the session 5 minutes after
        ctx.scheduler().every(30_000, () -> {
            if (online) {
                lastOnline = System.currentTimeMillis();
                save();
            }
        });
        // Prism started while already on a server
        ctx.scheduler().runOnClientThread(() -> {
            if (ctx.game().player() != null) joined();
        });
    }

    // ------------------------------------------------------------------ the session

    private void joined() {
        long now = System.currentTimeMillis();
        if (!online && (started == 0 || now - lastOnline > GRACE_MS)) {
            started = now;
            games.clear();
            current = null;
        }
        online = true;
        lastOnline = now;
        save();
    }

    private void left() {
        finish(null);
        online = false;
        lastOnline = System.currentTimeMillis();
        save();
    }

    void reset() {
        started = System.currentTimeMillis();
        lastOnline = started;
        games.clear();
        current = null;
        save();
    }

    long started() { return started; }

    /** Finished games, oldest first. */
    List<Game> games() { return new ArrayList<>(games); }

    // ------------------------------------------------------------------ reading the games

    private void moved(Location loc) {
        String kind = stats.replay() ? null : stats.game();   // a watched replay isn't your game
        if (kind != null && !kind.equals("bedwars") && !kind.equals("duels")) kind = null;   // sessions count Bed Wars and Duels
        if (current != null && (kind == null || !kind.equals(current.kind) || !same(loc, current))) finish(null);
        if (current == null && kind != null) {
            current = new Game();
            current.kind = kind;
            current.mode = loc == null ? "" : loc.mode();
            current.map = loc == null ? "" : loc.map();
            current.at = System.currentTimeMillis();
            current.started = kind.equals("duels");   // Bed Wars: once its start line comes
        }
    }

    private static boolean same(Location loc, Game g) {
        return loc == null || (String.valueOf(loc.mode()).equals(String.valueOf(g.mode)) && String.valueOf(loc.map()).equals(String.valueOf(g.map)));
    }

    private void title(TitleEvent e) {
        if (current == null || e.kind() != TitleEvent.Kind.TITLE) return;
        String t = e.text().toUpperCase(Locale.ROOT);
        if (t.contains("VICTORY")) finish("win");
        else if (t.contains("GAME OVER")) finish("loss");
    }

    void chat(ChatReceiveEvent e) {
        if (current == null || e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;   // game lines; player chat is skipped below
        prism.api.game.LocalPlayer me = ctx.game().player();
        if (me == null) return;
        for (String raw : e.message().split("\n")) line(raw.trim(), me.shownName());
    }

    /** One game line ("me": your name in game, your nick when nicked). */
    void line(String line, String me) {
        Game g = current;
        if (g == null || line.isEmpty()) return;
        if (line.equals(BW_START) && g.kind.equals("bedwars")) {
            g.started = true;
            g.at = System.currentTimeMillis();
            return;
        }
        if (!g.started || line.contains(":")) return;   // player chat has a colon; game lines don't
        Pattern mine = Pattern.compile("(^|[^A-Za-z0-9_])" + Pattern.quote(me) + "([^A-Za-z0-9_]|$)", Pattern.CASE_INSENSITIVE);
        if (line.startsWith("BED DESTRUCTION > ")) {
            if (line.startsWith("BED DESTRUCTION > Your Bed")) g.bedsLost++;
            else if (mine.matcher(line).find()) g.beds++;
            return;
        }
        Matcher m = FIRST.matcher(line);
        if (!m.matches() || NOT_A_KILL.matcher(line).find()) return;
        String victim = m.group(1);
        boolean fin = line.endsWith("FINAL KILL!");
        boolean byMe = mine.matcher(line.substring(victim.length())).find();
        if (victim.equalsIgnoreCase(me)) {
            if (fin) g.finalDeaths++;
            else if (DEATH_WORDS.matcher(line).find() || line.contains(" by ")) g.deaths++;   // reads like a death
        } else if (byMe) {
            if (fin) g.finals++;
            else g.kills++;
        }
    }

    /** The game ended: with its result, or (left, moved on) without one. */
    private void finish(String result) {
        Game g = current;
        if (g == null) return;
        current = null;
        long now = System.currentTimeMillis();
        if (result == null) {
            // left: a loss once the game had begun (a dodged Duels pregame isn't a game)
            boolean played = g.kind.equals("bedwars") ? g.started
                    : g.kills + g.deaths > 0 || now - g.at >= DUEL_PLAYED_MS;
            if (!played) return;
            result = "loss";
        }
        g.result = result;
        g.end = now;
        games.add(g);
        save();
    }

    // ------------------------------------------------------------------ saving

    private void load() {
        try {
            if (!Files.exists(file)) return;
            Object o = Json.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            started = Json.num(o, "started", 0).longValue();
            lastOnline = Json.num(o, "lastOnline", 0).longValue();
            Object list = Json.at(o, "games");
            if (list instanceof List) for (Object g : (List<?>) list) games.add(Game.of(g));
        } catch (Exception e) {
            ctx.log().warn("session file unreadable, starting a new one: " + e.getMessage());
            games.clear();
        }
    }

    private void save() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("started", started);
        m.put("lastOnline", lastOnline);
        List<Object> list = new ArrayList<>();
        for (Game g : games) list.add(g.json());
        m.put("games", list);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("session.json.tmp");
            Files.write(tmp, Json.write(m).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            ctx.log().warn("can't save the session: " + e.getMessage());
        }
    }
}
