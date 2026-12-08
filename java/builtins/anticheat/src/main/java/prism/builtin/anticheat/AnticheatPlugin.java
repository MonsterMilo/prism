package prism.builtin.anticheat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.event.PacketReceiveEvent;
import prism.api.event.PacketSendEvent;
import prism.api.game.LocalPlayer;
import prism.api.hypixel.Location;
import prism.api.hypixel.Party;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * Anticheat: the proxy's cheat checks on the other players in your Bed Wars games and Hypixel
 * /replay. The checks are a line-for-line port of the proxy's (benched to flag the same players at
 * the same moments for the same reasons on the same recordings).
 *
 * <p>The checks run on the network thread, on each packet as it comes; everything that touches
 * them holds {@link #lock}. Flags are said only in real Bed Wars games (not Ultimate, Rush, Lucky,
 * Armed or Swap) and replays, never about a teammate or your party in a game.
 */
public final class AnticheatPlugin implements Plugin {
    private static final Pattern NO_CHECK_MODES = Pattern.compile("ULTIMATE|RUSH|LUCKY|ARMED|SWAP", Pattern.CASE_INSENSITIVE);
    private static final String GAME_START = "Protect your bed and destroy the enemy beds";
    /** A player's check is said each time, but after 3 in 5 minutes at most every 5 s. */
    private static final int REPEAT_N = 3;
    private static final long REPEAT_WINDOW = 300_000, REPEAT_GAP = 5000;
    /** Party chat: the same flag on a player at most every 15 s. */
    private static final long PARTY_SAME = 15_000;
    /** The replay's bar comes every second while watching. */
    private static final long BAR_GONE = 3000;

    private PluginContext ctx;
    private final Object lock = new Object();
    private Adapter ac;
    private Packets packets;
    private AlertKind alert;
    private Reporter reporter;
    private final ServerLag lag = new ServerLag();
    private Setting<Boolean> pauseLag;
    private final Map<String, Setting<Boolean>> on = new LinkedHashMap<>();

    // guarded by lock
    private ReplayClock clock;
    private long barAt;
    private final Map<String, long[]> said = new HashMap<>();      // "uuid|check" -> {shown, times...}
    private final Map<String, List<Long>> seen = new HashMap<>();
    private final Map<String, Long> partySaid = new HashMap<>();
    /**
     * Flags waiting to be said, sent by {@link #flush()} once {@link #lock} is let go. Saying one
     * waits for the game's task queue, which the client thread holds while it handles chat (and its
     * chat handler here waits for {@link #lock}): said under the lock, the two waited on each other
     * and the game froze (a replay's bar comes every second, so mostly in replays).
     */
    private final List<prism.api.alert.Alert> toSay = new ArrayList<>();
    /** What went wrong already, so each kind is logged once (and the same failure isn't rebuilt forever). */
    private final Map<String, Integer> errors = new HashMap<>();
    /**
     * Whether the checks get packets here: in a Bed Wars game (its waiting lobby too, where the map
     * arrives), a replay, or a new world whose location isn't known yet. Not in lobbies or other games.
     */
    private volatile boolean feeding = true;
    /** Packets read even with every check off (who's on which team, and a new world). */
    private static final java.util.Set<String> ALWAYS = new java.util.HashSet<>(java.util.Arrays.asList(
            "S01PacketJoinGame", "S07PacketRespawn", "S38PacketPlayerListItem", "S3EPacketTeams"));

    /**
     * Packets are read and checked on this thread, in the order they came, so the network thread
     * only hands them over (chunks are big, and the checks take a moment).
     */
    private java.util.concurrent.ThreadPoolExecutor worker;
    /** Packets waiting at most: past this they're dropped (and it says so once). */
    private static final int QUEUE = 20_000;

        private volatile Location where;
    private volatile Set<String> party = Collections.emptySet();   // your party's uuids, you too

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        Section checks = ctx.settings().section("checks", "Checks").describe("What it flags").layout(Section.Layout.TILES);
        for (Checks.Check c : Checks.ALL.values()) on.put(c.id, checks.toggle(c.key, c.label, true).describe(c.menu));
        pauseLag = ctx.settings().section("general", "General").toggle("lag", "Pause in server lag", true)
                .describe("No flags while the server lags");
        alert = ctx.alerts().kind("cheat", "Cheat", 0xFFAA00AA, Route.CARD, Route.CHAT, Route.SOUND).priority(1);

        packets = new Packets(ctx.game());
        worker = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(QUEUE), r -> {
                    Thread t = new Thread(r, "Prism Anticheat");
                    t.setDaemon(true);
                    t.setPriority(Thread.NORM_PRIORITY - 1);
                    return t;
                }, (r, ex) -> {
                    if (!ex.isShutdown() && firstTime("queue")) ctx.log().warn("checks fell behind: some packets skipped (said once)");
                });
        ac = new Adapter(new Cfg(), this::flag);
        ac.onError = (type, e) -> {
            if (firstTime("check:" + type)) ctx.log().error("check failed on " + type + " (said once)", e);
        };

        ctx.events().on(PacketReceiveEvent.class, this::onPacket);
        ctx.events().on(PacketSendEvent.class, this::onSend);
        ctx.events().on(ChatReceiveEvent.class, this::onChat);
        ctx.events().on(LocationEvent.class, e -> onLocation(e.location()));
        ctx.scheduler().every(1000, this::whoAmI);
        reporter = new Reporter(ctx, this::live);
        ctx.commands().register(Command.builder("check")
                .description("Shows a player's cheat check scores")
                .usage("<player>")
                .executes(call -> {
                    if (call.args().size() == 2 && call.args().get(0).equalsIgnoreCase("wdr")) reporter.request(call.arg(1));   // the [WDR] button
                    else check(call.arg(0));
                })
                .build());
        onLocation(ctx.hypixel().location());
    }

    @Override
    public void onDisable() {
        java.util.concurrent.ThreadPoolExecutor w = worker;
        worker = null;
        if (w != null) {
            w.shutdownNow();
            try {
                w.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (lock) {
            ac.world();
        }
        packets.close();
    }

    /** Runs on the checks' thread, after everything handed over before it. */
    private void queue(Runnable r) {
        java.util.concurrent.ThreadPoolExecutor w = worker;
        if (w != null) w.execute(r);
    }

    // ------------------------------------------------------------------ where you are

    private void onLocation(Location loc) {
        where = loc;
        lag.reset();
        party = Collections.emptySet();
        Reporter r = reporter;
        if (r != null) ctx.scheduler().runOnClientThread(r::newGame);
        boolean feed = loc == null || (loc.is("BEDWARS") && loc.inGame()) || replay();
        boolean drop = feeding && !feed;
        feeding = feed;
        // after the packets already handed over, which belong to the last place
        queue(() -> {
            synchronized (lock) {
                if (drop) ac.world();   // a lobby or another game: nothing to check, drop the last world
                said.clear();
                seen.clear();
                partySaid.clear();
                toSay.clear();
            }
        });
        if (loc != null && loc.is("BEDWARS") && loc.inGame()) {
            ctx.hypixel().party().thenAccept(this::partyIs).exceptionally(e -> null);
        }
    }

    private void partyIs(Party p) {
        Set<String> ids = new HashSet<>();
        for (UUID u : p.members().keySet()) ids.add(u.toString());
        party = ids;
    }

    /** Your name as the tab list shows it (your nick while nicked), and your entity id. Client thread. */
    private void whoAmI() {
        LocalPlayer me = ctx.game().player();
        if (me == null) return;
        ac.myName = me.shownName();
        synchronized (lock) {
            if (ac.selfEid == null) ac.selfEid = me.entityId();
        }
    }

    private boolean replay() {
        Location loc = where;
        if (loc != null && (loc.is("REPLAY") || (loc.server() != null && loc.server().toLowerCase(Locale.ROOT).startsWith("replay")))) return true;
        return barAt != 0 && System.currentTimeMillis() - barAt < BAR_GONE;
    }

    /** A live Bed Wars game (not a replay): where a report can go. */
    private boolean live() {
        Location loc = where;
        return loc != null && loc.is("BEDWARS") && loc.inGame() && !replay();
    }

    /** A real Bed Wars game (not a mode with cheat-like items), or a replay. */
    private boolean showing(boolean replay) {
        if (replay) return true;
        Location loc = where;
        return loc != null && loc.is("BEDWARS") && loc.inGame() && (loc.mode() == null || !NO_CHECK_MODES.matcher(loc.mode()).find());
    }

    private boolean anyOn() {
        for (Setting<Boolean> s : on.values()) if (Boolean.TRUE.equals(s.get())) return true;
        return false;
    }

    // ------------------------------------------------------------------ packets (handed over on the network thread)

    private void onPacket(PacketReceiveEvent e) {
        if (e.name().equals("S03PacketTimeUpdate")) serverTime(e.packet());
        Integer id = Packets.SERVER.get(e.name());
        if (id == null) return;
        boolean checking = anyOn() && feeding;
        if (!checking && !ALWAYS.contains(e.name())) return;   // not read at all: chunks are big
        Object packet = e.packet();
        double real = System.currentTimeMillis();
        queue(() -> received(packet, id, checking, real));
    }

    /** The world time the server sends every second: its first long is the world's age in ticks. Network thread. */
    private void serverTime(Object packet) {
        try {
            for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                if (f.getType() != long.class || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                lag.time(System.currentTimeMillis(), f.getLong(packet));
                return;
            }
        } catch (Exception ex) {
            failed("S03PacketTimeUpdate", ex);
        }
    }

    /** The checks' thread. */
    private void received(Object packet, int id, boolean checking, double real) {
        Wire.Pk p = read(packet, id);
        if (p == null) return;
        try {
            synchronized (lock) {
                ac.track(p);
                boolean newWorld = p.name.equals("login") || p.name.equals("respawn");
                if (newWorld) feeding = true;   // until its location says otherwise
                if (!checking && !newWorld) return;
                double t = time(real);
                if (checking) lagStall(t, real);
                ac.packet(p, t, real);
            }
        } finally {
            flush();
        }
    }

    /** Says the flags the checks found. Never holding {@link #lock}. */
    private void flush() {
        List<prism.api.alert.Alert> now;
        synchronized (lock) {
            if (toSay.isEmpty()) return;
            now = new ArrayList<>(toSay);
            toSay.clear();
        }
        for (prism.api.alert.Alert a : now) {
            try {
                a.send();
            } catch (RuntimeException ex) {
                if (firstTime("say")) ctx.log().error("can't say a flag (said once)", ex);
            }
        }
    }

    /** Engine time up to which the server's lag is already a stall. Holds lock. */
    private double lagStallTo;

    /**
     * While the server lags, a stall the checks skip, the same as our own connection's: points
     * scored then don't count, not only the flag. Holds lock.
     */
    private void lagStall(double t, double real) {
        if (replay() || !pauseLag.get() || !lag.lagging((long) real)) return;
        if (t + 2000 - lagStallTo < 500) return;   // one stall each half second is plenty
        ac.engine.addStall(t - 1000, t + 2000, false);
        lagStallTo = t + 2000;
    }

    private void onSend(PacketSendEvent e) {
        Integer id = Packets.CLIENT.get(e.name());
        if (id == null) return;
        if (!feeding || !anyOn()) return;
        Object packet = e.packet();
        double real = System.currentTimeMillis();
        queue(() -> sent(packet, id, real));
    }

    /** The checks' thread. */
    private void sent(Object packet, int id, double real) {
        Wire.Pk p;
        try {
            if (!packets.ready()) return;
            p = Wire.client(id, packets.bytes(packet));
        } catch (Exception ex) {
            failed(packet.getClass().getSimpleName(), ex);
            return;
        }
        if (p == null) return;
        try {
            synchronized (lock) {
                if (!anyOn()) return;
                double t = time(real);
                if (p.name.equals("position")) ac.self(p.x, p.y, p.z, t);
                else if (p.flags != 255) ac.selfPlace(t);
            }
        } finally {
            flush();
        }
    }

    private Wire.Pk read(Object packet, int id) {
        try {
            if (!packets.ready()) return null;
            if (id == 0x21 || id == 0x26) {
                Wire.Pk p = packets.chunk(packet, id);
                if (p != null) return p;
            }
            byte[] b = packets.bytes(packet);
            return Wire.parse(id, b, 0, b.length, true);
        } catch (Exception ex) {
            failed(packet.getClass().getSimpleName(), ex);
            return null;
        }
    }

    private void failed(String what, Exception ex) {
        if (firstTime("read:" + what)) ctx.log().error("can't read " + what + " (said once)", ex);
    }

    /** True the first time this kind of failure happens. */
    private boolean firstTime(String what) {
        synchronized (errors) {
            return errors.merge(what, 1, Integer::sum) == 1;
        }
    }

    /** Engine time: the wall clock, or the replay's own clock. Holds lock. */
    private double time(double real) {
        boolean replay = replay();
        ac.engine.inferGround = replay;
        ac.skipTeammates = !replay;
        if (!replay) {
            clock = null;
            return real;
        }
        if (clock == null) clock = new ReplayClock(real);
        return clock.now(real);
    }

    // ------------------------------------------------------------------ chat (client thread)

    private void onChat(ChatReceiveEvent e) {
        String m = e.message();
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) {
            if (!ReplayClock.BAR.matcher(m).find()) return;
            synchronized (lock) {
                double real = System.currentTimeMillis();
                barAt = (long) real;
                if (clock == null) clock = new ReplayClock(real);
                ReplayClock.Jump jump = clock.bar(m, real);
                if (jump == null && clock.changed) {
                    // Paused, played or a new speed: the bar says so up to a second late, and points from
                    // another speed don't count at 1.0x, so the scores start again after a short gap.
                    ac.jump(clock.t - 1500, clock.t + 1500, true);
                }
                if (jump != null) {
                    // Back over a bit already watched: the scores start again (or it flags only the
                    // second time through), and its flags are said again.
                    ac.jump(jump.from, jump.to, jump.back);
                    said.clear();
                    seen.clear();
                }
            }
            flush();
            return;
        }
        if (m.contains(GAME_START)) {
            synchronized (lock) {
                ac.engine.clearScores();
            }
            flush();
        }
    }

    // ------------------------------------------------------------------ flags

    /** Holds lock (called from the checks). */
    private void flag(Engine.Player p, String name, String check, double vl, String reason, double t) {
        Checks.Check c = Checks.ALL.get(check);
        if (c == null || !Boolean.TRUE.equals(on.get(check).get())) return;
        boolean replay = replay();
        if (!showing(replay)) return;
        if (!replay && p.uuid != null && party.contains(p.uuid)) return;
        if (p.gamemode == 3 || ac.engine.hidden(p)) return;   // spectating (dead or out): never flagged
        if (replay && clock != null && !clock.normal()) return;   // paused, or not at 1.0x
        if (!replay && pauseLag.get() && lag.lagging(System.currentTimeMillis())) return;   // everyone looks odd while the server lags
        if (!repeatOk((p.uuid != null ? p.uuid : name) + "|" + check, t)) return;

        Adapter.Team team = ac.teamOf(name);
        String code = team != null ? Adapter.colour(team.prefix) : null;
        String shown = code != null ? "§" + code + name : ctx.game().name(name);   // their team colour
        String v = Js.num(vl);
        String at = replay && clock != null ? clock.label() : null;
        String why = reason == null || reason.isEmpty() ? "" : "\n§7" + Character.toUpperCase(reason.charAt(0)) + reason.substring(1);
        String hover = "§d" + c.label + "\n" + Style.HOVER_RULE + "\n" + shown + "§7: §eVL " + v + why + "\n\n"
                + (at != null ? "§8Seen at " + at + " in this replay.\n" : "") + "§8" + c.about;
        String line = Style.TAG + (at != null ? "§8[Replay " + at + "] " : "") + shown + " §7flagged §d" + c.label + Style.source("VL " + v);

        String partyLine = null;
        if (!replay) {
            String key = name.toLowerCase(Locale.ROOT) + "|" + check;
            Long last = partySaid.get(key);
            if (last == null || System.currentTimeMillis() - last >= PARTY_SAME) {
                partySaid.put(key, System.currentTimeMillis());
                partyLine = (name + " flagged " + c.label + " (VL " + v + ")").replaceAll("§.", "");
                if (partyLine.length() > 96) partyLine = partyLine.substring(0, 96);
            }
        }
        toSay.add(alert.alert().player(name).text(c.label + " (VL " + v + ")").chat(line).hover(hover).party(partyLine)
                .buttons(replay ? new prism.api.chat.Button[0] : new prism.api.chat.Button[] {reporter.button(name)}));   // said once the lock is let go
    }

    /** Whether this flag is said (see REPEAT_N): the scores still count every one. */
    private boolean repeatOk(String key, double t) {
        List<Long> times = seen.get(key);
        long now = (long) t;
        if (times == null || (!times.isEmpty() && now < times.get(times.size() - 1))) {
            times = new ArrayList<>();
            seen.put(key, times);
            said.remove(key);
        }
        times.add(now);
        while (now - times.get(0) > REPEAT_WINDOW) times.remove(0);
        long[] shown = said.get(key);
        if (times.size() > REPEAT_N && shown != null && shown[0] != 0 && now - shown[0] < REPEAT_GAP) return false;
        said.put(key, new long[] {now});
        return true;
    }

    // ------------------------------------------------------------------ /check

    private void check(String name) {
        List<String[]> rows = new ArrayList<>();
        String shown, code;
        synchronized (lock) {
            Engine.Player p = ac.find(name);
            if (p == null) {
                ctx.game().say("Nothing seen from " + ctx.game().name(name) + " §7yet §8(not in this game, or not near you)");
                return;
            }
            shown = ac.nameOf(p);
            Adapter.Team team = ac.teamOf(shown);
            code = team != null ? Adapter.colour(team.prefix) : null;
            List<Checks.Check> flagged = new ArrayList<>(), clean = new ArrayList<>(), off = new ArrayList<>();
            for (Checks.Check c : Checks.ALL.values()) {
                if (!Boolean.TRUE.equals(on.get(c.id).get())) off.add(c);
                else if (p.vl(c.id) > 0) flagged.add(c);
                else clean.add(c);
            }
            flagged.sort((a, b) -> {
                int fa = alerted(p, a) ? 1 : 0, fb = alerted(p, b) ? 1 : 0;
                return fa != fb ? fb - fa : Double.compare(p.vl(b.id), p.vl(a.id));
            });
            for (Checks.Check c : flagged) {
                String vl = Js.num(Js.round(p.vl(c.id) * 10) / 10);
                String text = c.label + Style.DASH + (alerted(p, c) ? "§cflagged" + Style.source("VL " + vl) : "§eVL " + vl + "§8/" + Js.num(c.limit));
                String why = p.why.get(c.id);
                rows.add(new String[] {text, "§d" + c.label + "\n" + Style.HOVER_RULE + "\n" + (why != null ? "§7Last time: §f" + why : "§7" + c.about)});
            }
            if (!clean.isEmpty()) rows.add(new String[] {"Nothing on" + Style.DASH + "§a" + labels(clean, "§7, §a"), null});
            if (!off.isEmpty()) rows.add(new String[] {"Off" + Style.DASH + "§8" + labels(off, ", "), null});
        }
        ctx.game().say("Cheat checks" + Style.SEP + (code != null ? "§" + code + shown : ctx.game().name(shown)));
        ctx.game().say(Style.RULE);
        for (int i = 0; i < rows.size(); i++) ctx.game().say(Style.row(rows.get(i)[0], i == rows.size() - 1), rows.get(i)[1]);
    }

    private static boolean alerted(Engine.Player p, Checks.Check c) {
        Double at = p.alertAt.get(c.id);
        return at != null && at != 0;
    }

    private static String labels(List<Checks.Check> list, String sep) {
        StringBuilder b = new StringBuilder();
        for (Checks.Check c : list) b.append(b.length() == 0 ? "" : sep).append(c.label);
        return b.toString();
    }
}
