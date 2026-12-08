package prism.builtin.anticheat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static prism.builtin.anticheat.Js.adiff;
import static prism.builtin.anticheat.Js.fixed;
import static prism.builtin.anticheat.Js.hypot;
import static prism.builtin.anticheat.Js.num;
import static prism.builtin.anticheat.Js.wrap;
import static prism.builtin.anticheat.Js.yawTo;

/**
 * The cheat checks: what other players do, read only from what the server sends. The same checks
 * as Milo's proxy (its ac-engine.js), ported line for line so a game flags the same way in both:
 * the bench runs both on the same recordings and the flags must match.
 *
 * <p>Input: {@link #feed} with the time each packet arrived (ms). Output: {@link Flags#flag}.
 * Not thread-safe: one thread feeds it (the network thread).
 *
 * <p>The checks (the cheats that are common and not patched on Hypixel):
 * <ul>
 * <li>Eagle: legit scaffold, 1-3 tick crouches at every block while bridging</li>
 * <li>Scaffold: keep-y, tower, telly loops, bridging backwards too fast, impossible aim, safewalk</li>
 * <li>FastMine: blocks broken before the server's own progress reached 100%</li>
 * <li>BreakDelay: the next block started 0-2 ticks after a break (vanilla waits 6)</li>
 * <li>Timer: frozen in mid-air, then carrying on from the same spot</li>
 * <li>Stasis: hanging still in mid-air while still turning, building, swinging or throwing a pearl</li>
 * <li>Displace: the head turned away for 1-3 updates exactly at a hit, then straight back</li>
 * <li>KillAura: the head snapping between players in reach while hitting</li>
 * <li>AntiFireball: the head snapping onto a fireball as it's hit back</li>
 * <li>AutoTool: the right tool in hand on the tick mining starts, and straight back after</li>
 * <li>AutoBlock: 1-tick unblocks at every hit</li>
 * <li>BlockHit: blocking with the sword right after nearly every hit</li>
 * <li>AutoDefend: a layer of bed defense placed faster than by hand</li>
 * <li>AutoClutch: knocked off, then catching the fall with blocks in a few ticks</li>
 * <li>AutoBlockIn: walls around themselves one per tick, turning between two ticks</li>
 * <li>JumpReset: jumping on the exact tick the knockback lands, on most hits</li>
 * </ul>
 */
final class Engine {
    static final double TICK = 50;

    // ---- Blocks ----
    /** Blocks you can't stand on and that don't stop a ray (plants, torches, liquids...). */
    static final Set<Integer> PASSABLE = set(0, 6, 8, 9, 10, 11, 27, 28, 30, 31, 32, 37, 38, 39, 40, 50, 51, 55, 59, 63, 66, 68, 69, 70, 72, 75, 76, 77, 83, 90, 104, 105, 106, 115, 119, 131, 132, 141, 142, 143, 147, 148, 157, 171, 175, 176, 177);
    /** Liquids, web, ladder, vine, soul sand. */
    static final Set<Integer> CLIMB_OR_SLOW = set(8, 9, 10, 11, 30, 65, 106, 88);
    static final Set<Integer> SWORDS = set(267, 268, 272, 276, 283);
    /** Pickaxes, axes, shears. */
    static final Set<Integer> TOOLS = set(270, 274, 257, 278, 285, 271, 275, 258, 279, 286, 359);
    static final Set<Integer> PICKS = set(270, 274, 257, 278, 285), AXES = set(271, 275, 258, 279, 286);
    static final int LADDER = 65, WEB = 30;
    /** Fences, gates, walls: 1.5 high. */
    static final Set<Integer> TALL = set(85, 113, 107, 139, 183, 184, 185, 186, 187, 188, 189, 190, 191, 192);
    /** How far the game makes you fall from standing still in the air, after n ticks. */
    static final double[] FALL = new double[401];
    static {
        double v = 0, d = 0;
        for (int i = 1; i <= 400; i++) { v = (v - 0.08) * 0.98; d -= v; FALL[i] = d; }
    }
    static final int[][] FACES = {{0, -1, 0}, {0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};
    static final double[] STAND_HEIGHTS = {0, 0.5, 0.0625, 0.5625, 0.875, 0.125};

    private static Set<Integer> set(int... v) {
        Set<Integer> s = new HashSet<>();
        for (int x : v) s.add(x);
        return s;
    }

    static boolean solid(int state) { return state > 0 && !PASSABLE.contains(state >> 4); }

    static boolean isBlockItem(int id) { return id > 0 && id < 256; }

    /** Whether the auto tool would pick this tool for this block. */
    static boolean toolFits(int tool, int state) {
        int b = state > 0 ? state >> 4 : -1;
        if (b < 0) return false;
        if (tool == 359) return b == 35;
        if (PICKS.contains(tool)) return b == 121 || b == 49 || b == 159 || b == 172 || b == 1 || b == 4 || b == 24 || b == 98;
        if (AXES.contains(tool)) return b == 5 || b == 17 || b == 65 || b == 47 || b == 54;
        return false;
    }

    static long bkey(int x, int y, int z) { return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (z & 0x3FFFFFF); }

    static int fl(double v) { return (int) Math.floor(v); }

    // ---- What the checks remember ----
    static final class Pos {
        double t, x, y, z, gap = Double.NaN;
        boolean g, tp, spawn;

        Pos(double t, double x, double y, double z, boolean g) { this.t = t; this.x = x; this.y = y; this.z = z; this.g = g; }
    }

    static final class Rot {
        double t, yaw, pitch;

        Rot(double t, double yaw, double pitch) { this.t = t; this.yaw = yaw; this.pitch = pitch; }
    }

    static final class Crouch {
        final double t, ms;
        final Double edge;
        boolean split;

        Crouch(double t, double ms, Double edge) { this.t = t; this.ms = ms; this.edge = edge; }
    }

    static final class Place {
        double t, feetY, px, pz, yaw, pitch;
        int x, y, z, state;
        boolean under, air, onto, sneak, falling;
        Bed bed;
    }

    static final class Brk {
        double t, t0, from, afterBreak;
        int stage, x, y, z, n, block;
        List<double[]> hist;
        Brk lastBreak;
    }

    static final class Dig {
        long k;
        int x, y, z, max, last, n, block;
        double t0, from, afterBreak, ended, goneAt;
        List<double[]> hist;
        Brk lastBreak;
        boolean toolIn, toolCounted, done;
    }

    static final class Held {
        final double t;
        final int id, prev;

        Held(double t, int id, int prev) { this.t = t; this.id = id; this.prev = prev; }
    }

    static final class Hurt {
        final double t;
        final boolean fall;

        Hurt(double t, boolean fall) { this.t = t; this.fall = fall; }
    }

    static final class EaglePoint {
        final double amount, t, limit;
        final String reason;

        EaglePoint(double amount, String reason, double t, double limit) { this.amount = amount; this.reason = reason; this.t = t; this.limit = limit; }
    }

    static final class Unblock {
        final double t, ms;
        final boolean swing, fight;

        Unblock(double t, double ms, boolean swing, boolean fight) { this.t = t; this.ms = ms; this.swing = swing; this.fight = fight; }
    }

    static final class BhSwing {
        final double t;
        Double blockAt;

        BhSwing(double t) { this.t = t; }
    }

    static final class BhHit {
        final double t;
        final Double del;

        BhHit(double t, Double del) { this.t = t; this.del = del; }
    }

    static final class Obj {
        int type;
        double x, y, z, t;
        final List<double[]> path = new ArrayList<>();
        Egg egg;
        double[] v;
        List<double[]> vh;
    }

    static final class Egg {
        final double t, x, y, z;
        double[] v;

        Egg(double t, double x, double y, double z) { this.t = t; this.x = x; this.y = y; this.z = z; }
    }

    static final class Stall {
        final double from, to;
        final boolean tp;

        Stall(double from, double to, boolean tp) { this.from = from; this.to = to; this.tp = tp; }
    }

    static final class Explosion {
        final double t, x, y, z;

        Explosion(double t, double x, double y, double z) { this.t = t; this.x = x; this.y = y; this.z = z; }
    }

    static final class Pending {
        final int x, y, z, state;
        final double t;

        Pending(int x, int y, int z, int state, double t) { this.x = x; this.y = y; this.z = z; this.state = state; this.t = t; }
    }

    static final class Bed {
        final int x, y, z, hx, hz, dir;
        final long k;

        Bed(int x, int y, int z, int hx, int hz, int dir) { this.x = x; this.y = y; this.z = z; this.hx = hx; this.hz = hz; this.dir = dir; this.k = bkey(x, y, z); }
    }

    static final class Hang {
        double from, y, amt;
        final List<Double> signs = new ArrayList<>();
        final Set<String> kinds = new HashSet<>();
        boolean voidBelow;
    }

    static final class Jr { double t, y0, peak; boolean rose; }

    static final class Climb { double t0, y0, step, at; }

    static final class Fall {
        final double x, y, z, t;

        Fall(double x, double y, double z, double t) { this.x = x; this.y = y; this.z = z; this.t = t; }
    }

    static final class Clutch {
        double t0, t, score;
        String reason;
        final List<int[]> blocks = new ArrayList<>();
    }

    static final class SafeRun {
        double t0, last, px0, pz0, yaw0, t3, ymin, ymax, pmin, pmax;
        int n, x0, z0, bad, aimed;
        boolean broken, done;
    }

    static final class DsRun { Place first, last; int n; boolean done; }

    static final class RjRun { double t0, last, ps, prevYaw = Double.NaN; int y, n, jumps, np; boolean done; }

    static final class Raven { int n; final Set<Integer> yaws = new HashSet<>(); double last; }

    static final class ShellE {
        final double t;
        final String cell, dir;
        final boolean low;

        ShellE(double t, String cell, String dir, boolean low) { this.t = t; this.cell = cell; this.dir = dir; this.low = low; }
    }

    static final class RingE {
        final double t, px, pz;
        final String spot, dir, face;

        RingE(double t, String spot, String dir, String face, double px, double pz) { this.t = t; this.spot = spot; this.dir = dir; this.face = face; this.px = px; this.pz = pz; }
    }

    static final class ToolNext {
        final double t;
        final int id;
        final Brk after;

        ToolNext(double t, int id, Brk after) { this.t = t; this.id = id; this.after = after; }
    }

    static final class Flick {
        final double t, dir, deg;
        final Player onto;

        Flick(double t, double dir, double deg, Player onto) { this.t = t; this.dir = dir; this.deg = deg; this.onto = onto; }
    }

    static final class AuraSwitch {
        final double t, deg;
        final String[] names;

        AuraSwitch(double t, double deg, String[] names) { this.t = t; this.deg = deg; this.names = names; }
    }

    static final class InvisEff { final double t, dur; InvisEff(double t, double dur) { this.t = t; this.dur = dur; } }

    static final class LastUse { final double end, ms; LastUse(double end, double ms) { this.end = end; this.ms = ms; } }

    /** A player near them: who, and where. */
    static final class Near {
        final Player q;
        final Pos at;

        Near(Player q, Pos at) { this.q = q; this.at = at; }
    }

    /** One player (kept across respawns within a game, by UUID). */
    static final class Player {
        int id;
        final String uuid;
        String name;
        double seen;
        double x, y, z, yaw, pitch;
        boolean onGround = true;
        double lastMove, lastUpdate;
        /** null only for "you" (see {@link Engine#nearAt}). */
        List<Pos> track = new ArrayList<>();
        List<Rot> rots = new ArrayList<>();
        int flags;
        boolean sneak, sprint, use;
        double sneakStart;
        List<Crouch> crouches = new ArrayList<>();
        double useEnd;
        List<Unblock> unblocks = new ArrayList<>();
        int held = -1, heldMeta;
        double heldChanged;
        final List<Double> swings = new ArrayList<>();
        double hurtAt = -1e9, knockAt = -1e9, velAt = -1e9;
        int speedAmp;
        final List<Place> places = new ArrayList<>();
        final List<Brk> breaks = new ArrayList<>();
        Dig dig;
        Map<String, Double> vl = new HashMap<>(), alertAt = new HashMap<>(), count = new HashMap<>();
        Map<String, String> why = new HashMap<>();
        double towerUntil;
        double spawnAt;
        boolean isYou;

        Fall fall;
        Climb climb;
        Hang hang;
        Jr jr;
        Clutch clutchPend;
        SafeRun safeRun;
        List<BhSwing> bhPend;
        List<BhHit> bhHits;
        int displaceHits, clutches, jrN, jrR;
        List<Integer> fastMine;
        List<Double> gaps, gapT;
        boolean jrFlagged;
        List<EaglePoint> eaglePend;
        double eagleLastAdd;
        boolean invis;
        String invisKind;
        double invisSince, invisY;
        InvisEff invisEff;
        LastUse lastUse;
        double useOn, lastSameAt, streamUntil;
        boolean metaSeen;
        Double sneakEdge;
        double useStart;
        int useItem, useMeta;
        double sprintUseFrom;
        List<Held> heldHistory;
        /** null only for "you". */
        List<Hurt> hurts;
        int gamemode = -1;
        double blindAt, blindFlagAt;
        List<Double> swingQ;
        double displaceSeen;
        double tellyLook, tellyAt, lockAt;
        DsRun dsRun;
        List<Crouch> dsCr;
        RjRun rjRun;
        List<ShellE> shell;
        double blockInAt;
        List<Double> robotTurns;
        List<RingE> ring;
        ToolNext toolNext;
        int toolNextN;
        List<Double> toolNextMs;
        int autoToolN;
        double autoToolAt;
        int fbDeflects;
        List<Flick> auraFlicks;
        double auraAt, displaceFlagAt;
        List<AuraSwitch> auraSw;
        int tickRun;
        double tickRunFrom, fastPlaceAt, eagleAt;
        double skipKey = Double.NaN, skipKeyAt, skipFrom = Double.NaN, skipNext, skipAddAt;
        int skipN;
        double fellFrom = Double.NaN, bridgeFallAt;
        double keepYAt, backAt, rotAt;
        int rotFails;
        Raven raven;
        double ravenAt, towerAt;
        Brk gapFor;
        double stasisAt = Double.NaN;
        double hitClutchAt, clutchAt, clutchScore;
        double abAt, defendAt;

        Player(int id, String uuid, double t) { this.id = id; this.uuid = uuid; this.seen = t; }

        /** "you", as a player near someone. */
        static Player you() {
            Player p = new Player(-1, null, 0);
            p.name = "you";
            p.track = null;
            p.isYou = true;
            return p;
        }

        double vl(String check) { Double v = vl.get(check); return v == null ? 0 : v; }
    }

    /** Where flags go. */
    interface Flags { void flag(Player player, String check, double vl, String reason, double t); }

    /** A player's team colour code, or null (who's on whose team). */
    interface Teams { String teamOf(Player p); }

    // ---- The engine ----
    final Cfg cfg;
    final World world = new World();
    final Map<Integer, Player> players = new LinkedHashMap<>();   // entity id -> player
    final Map<String, Player> byUuid = new LinkedHashMap<>();     // uuid -> player (survives respawns within a game)
    final Map<Integer, Obj> objects = new LinkedHashMap<>();
    Pos self;
    List<Pos> selfTrack = new ArrayList<>();
    final Player selfQ = Player.you();
    double selfPlaceAt = -1e9;
    double selfHurtAt = -1e9;
    List<Double> selfHurts = new ArrayList<>();
    List<Explosion> explosions = new ArrayList<>();
    List<Pending> pending = new ArrayList<>();
    List<Stall> stalls = new ArrayList<>();
    List<Stall> choppy = new ArrayList<>();
    List<Egg> eggs = new ArrayList<>();
    final Map<Long, Double> placedAt = new HashMap<>();
    final Map<Long, Double> slowAt = new HashMap<>();
    /** Where a cobweb was broken, and when. */
    final Map<Long, Double> webGoneAt = new HashMap<>();
    final Map<Long, Double> clearedAt = new HashMap<>();
    Set<Player> eagleWaiting = new LinkedHashSet<>();
    double prunedAt, lastMoveAt;
    /** Watching a Hypixel /replay: standing is worked out (its updates say nobody is). */
    boolean inferGround;
    Teams teams;
    private final Flags flags;

    Engine(Flags flags, Cfg cfg) {
        this.flags = flags;
        this.cfg = cfg;
    }

    void reset() {
        world.clear(); players.clear(); byUuid.clear(); objects.clear();
        explosions = new ArrayList<>(); pending = new ArrayList<>(); eggs = new ArrayList<>(); stalls = new ArrayList<>(); choppy = new ArrayList<>();
        placedAt.clear(); slowAt.clear(); webGoneAt.clear(); clearedAt.clear(); selfTrack = new ArrayList<>(); eagleWaiting = new LinkedHashSet<>();
    }

    /** A new game: everyone starts clean (what they did in the waiting lobby doesn't count). */
    void clearScores() {
        Set<Player> all = new LinkedHashSet<>(byUuid.values());
        all.addAll(players.values());
        for (Player p : all) {
            p.vl = new HashMap<>(); p.alertAt = new HashMap<>(); p.why = new HashMap<>(); p.count = new HashMap<>();
            p.displaceHits = 0; p.clutches = 0; p.clutchPend = null; p.fastMine = new ArrayList<>(); p.gaps = new ArrayList<>(); p.jrN = 0; p.jrR = 0; p.jrFlagged = false; p.jr = null;
            p.eaglePend = new ArrayList<>(); p.eagleLastAdd = 0;
            p.bhPend = new ArrayList<>(); p.bhHits = new ArrayList<>(); p.safeRun = null;
        }
    }

    // ---------- input ----------
    void feed(String type, Ev d, double t) {
        // Held Eagle points are released on time, not only when that player next moves.
        if (!eagleWaiting.isEmpty()) {
            for (Iterator<Player> it = eagleWaiting.iterator(); it.hasNext(); ) {
                Player p = it.next();
                if (p.eaglePend != null && !p.eaglePend.isEmpty()) flushEagle(p, t);
                if (p.eaglePend == null || p.eaglePend.isEmpty()) it.remove();
            }
        }
        // The recent-block lists are trimmed by age once a second.
        if (t - prunedAt >= 1000 || t < prunedAt) prune(t);
        if (type.equals("move") || type.equals("look") || type.equals("teleport")) {
            // Our own lag / the server's: nobody's updates for a while, then a bunch at once.
            if (lastMoveAt != 0 && t - lastMoveAt > 250 && players.size() >= 2) addStall(lastMoveAt, t, false);
            // Shorter hiccups too (0.18 s+): a choppy connection, updates then come in bunches.
            if (lastMoveAt != 0 && t - lastMoveAt >= 180 && players.size() >= 2) {
                choppy.add(new Stall(lastMoveAt, t, false));
                if (choppy.size() > 30) choppy.remove(0);
            }
            lastMoveAt = t;
        }
        switch (type) {
            // The server moved you (death, spectating, a teleport): the next moment of everyone
            // else's updates is a reload, not their movement.
            case "selfTeleport": addStall(t, t + 1500, true); break;
            case "chunk": world.chunk(d.chunkX, d.chunkZ, d.groundUp, d.bitMap, d.data); break;
            case "bulk":
                if (d.columns != null) world.columns(d.xs, d.zs, d.bitMaps, d.columns, d.sky);
                else world.bulk(d.xs, d.zs, d.bitMaps, d.data, d.sky);
                break;
            case "spawn": spawn(d, t); break;
            case "move": move(d, false, t); break;
            case "teleport": move(d, true, t); break;
            case "look": look(d.id, d.yaw, d.pitch, t, d.onGround); break;
            case "head": look(d.id, d.yaw, null, t, null); break;
            case "velocity": velocity(d, t); break;
            case "meta": meta(d, t); break;
            case "swing": {
                Player p = players.get(d.id);
                if (p != null) {
                    p.swings.add(t);
                    if (p.swings.size() > 60) p.swings.remove(0);
                    onSwing(p, t);
                    stasisLife(p, t, "swing");
                }
                break;
            }
            case "hurt": hurt(d.id, t); break;
            case "equip": equip(d, t); break;
            case "attr": { Player p = players.get(d.id); if (p != null) p.speedAmp = d.speedAmp; break; }
            case "effect": effect(d, t); break;
            case "gamemode": {
                Player p = d.uuid != null ? byUuid.get(d.uuid) : null;
                if (p != null) { p.gamemode = d.mode; if (d.mode == 3 && p.invis) p.invisKind = "dead"; }
                break;
            }
            case "breakAnim": breakAnim(d, t); break;
            case "block": block(d.x, d.y, d.z, d.state, t); break;
            case "multi":
                for (int[] r : d.records) block((d.chunkX << 4) + (r[0] >> 4), r[1], (d.chunkZ << 4) + (r[0] & 15), r[2], t);
                break;
            case "explosion":
                explosions.add(new Explosion(t, d.x, d.y, d.z));
                if (explosions.size() > 30) explosions.remove(0);
                break;
            case "object": object(d, t); break;
            case "destroy": for (int id : d.ids) { players.remove(id); objects.remove(id); } break;
            case "self":
                self = new Pos(t, d.x, d.y, d.z, false);
                selfTrack.add(self);
                if (selfTrack.size() > 60) selfTrack.remove(0);
                break;
            case "selfPlace": selfPlaceAt = t; break;
            case "selfHurt":
                selfHurtAt = t;
                selfHurts.add(t);
                if (selfHurts.size() > 30) selfHurts.remove(0);
                break;
            default: break;
        }
        if (!pending.isEmpty()) flushPending(t);
    }

    private void block(double x, double y, double z, int state, double t) { block((int) x, (int) y, (int) z, state, t); }

    private void velocity(Ev d, double t) {
        Player p = players.get(d.id);
        if (p != null) { p.velAt = t; p.fall = null; return; }
        Obj o = objects.get(d.id);
        if (o != null && d.vx != null) {
            o.v = new double[] {d.vx, d.vy, d.vz};
            if (o.egg != null) o.egg.v = o.v;
            if (o.type == 63) {
                boolean big = hypot(d.vx, d.vz) > 500;
                double[] prev = null;
                if (big && o.vh != null) for (double[] e : o.vh) if (hypot(e[0], e[1]) > 500) prev = e;
                if (o.vh == null) o.vh = new ArrayList<>();
                o.vh.add(new double[] {d.vx, d.vz, t, d.vy});
                if (o.vh.size() > 40) o.vh.remove(0);
                if (prev != null && prev[0] * d.vx + prev[1] * d.vz < 0) fireballFlip(o, prev, t);
            }
        }
    }

    private void object(Ev d, double t) {
        Obj o = new Obj();
        o.type = d.type; o.x = d.x; o.y = d.y; o.z = d.z; o.t = t;
        o.path.add(new double[] {d.x, d.y, d.z, t});
        objects.put(d.id, o);
        // Bridge eggs: Hypixel sends the egg once (often without moves), so keep where it
        // started and where it flies for a few seconds.
        if (d.type == 62) {
            o.egg = new Egg(t, d.x, d.y, d.z);
            eggs.add(o.egg);
            if (eggs.size() > 20) eggs.remove(0);
        }
        if (d.type == 65) {   // ender pearl: thrown by whoever's eyes it starts at
            Player best = null;
            double bd = 2.5;
            for (Player q : players.values()) {
                double dd = hypot(q.x - d.x, q.y + 1.5 - d.y, q.z - d.z);
                if (dd < bd) { bd = dd; best = q; }
            }
            if (best != null) stasisLife(best, t, "pearl");
        }
    }

    /** Lag stalls are kept for 30 s by time. */
    void addStall(double from, double to, boolean tp) {
        stalls.add(new Stall(from, to, tp));
        while (stalls.size() > 1 && (to - stalls.get(0).to > 30000 || stalls.size() > 1000)) stalls.remove(0);
    }

    private void prune(double t) {
        prunedAt = t;
        placedAt.values().removeIf(v -> t - v > 5000);
        clearedAt.values().removeIf(v -> t - v > 10000);
        slowAt.values().removeIf(v -> t - v > 60000);
        webGoneAt.values().removeIf(v -> t - v > 60000);
    }

    private void spawn(Ev d, double t) {
        Player p = d.uuid != null && !d.uuid.isEmpty() ? byUuid.get(d.uuid) : null;
        if (p != null) {
            for (Iterator<Map.Entry<Integer, Player>> it = players.entrySet().iterator(); it.hasNext(); ) if (it.next().getValue() == p) it.remove();
            // A new life (or back in range): what they were doing before doesn't carry over.
            p.id = d.id; p.track = new ArrayList<>(); p.rots = new ArrayList<>(); p.dig = null;
            p.fall = null; p.climb = null; p.hang = null; p.jr = null; p.clutchPend = null; p.safeRun = null; p.bhPend = new ArrayList<>();
        } else {
            p = new Player(d.id, d.uuid, t);
            if (d.uuid != null && !d.uuid.isEmpty()) byUuid.put(d.uuid, p);
        }
        if (d.name != null && !d.name.isEmpty()) p.name = d.name;
        players.put(d.id, p);
        p.x = d.x; p.y = d.y; p.z = d.z; p.yaw = d.yaw != null ? d.yaw : 0; p.pitch = d.pitch != null ? d.pitch : 0;
        p.lastMove = t; p.lastUpdate = t; p.spawnAt = t;
        if (d.item != null) p.held = d.item;
        Pos e = new Pos(t, p.x, p.y, p.z, true);
        e.spawn = true;
        p.track.add(e);
    }

    private void move(Ev d, boolean abs, double t) {
        Player p = players.get(d.id);
        if (p == null) {
            Obj o = objects.get(d.id);
            if (o != null) {
                if (abs) { o.x = d.x; o.y = d.y; o.z = d.z; } else { o.x += d.dx; o.y += d.dy; o.z += d.dz; }
                o.path.add(new double[] {o.x, o.y, o.z, t});
                if (o.path.size() > 80) o.path.remove(0);
            }
            return;
        }
        if (p.eaglePend != null && !p.eaglePend.isEmpty()) flushEagle(p, t);
        double ox = p.x, oy = p.y, oz = p.z;
        if (abs) { p.x = d.x; p.y = d.y; p.z = d.z; } else { p.x += d.dx; p.y += d.dy; p.z += d.dz; }
        boolean wasGround = p.onGround;
        if (d.onGround != null) p.onGround = d.onGround || standing(p);
        if (p.invis) invisMove(p, t);
        double gap = t - p.lastUpdate;
        if (!abs) checkTower(p, t, gap, p.y - oy); else p.climb = null;
        if (p.jr != null) trackJumpReset(p, t, abs, oy);
        p.lastUpdate = t;
        boolean moved = p.x != ox || p.y != oy || p.z != oz;
        if (moved) checkHitHang(p, t, wasGround, ox, oy, oz);
        if (moved) p.lastMove = t;
        Pos e = new Pos(t, p.x, p.y, p.z, p.onGround);
        e.tp = abs; e.gap = gap;
        p.track.add(e);
        if (p.track.size() > 120) p.track.remove(0);
        // The hang is judged before this update's look clears it.
        if (moved) checkStasisEnd(p, t, ox, oy, oz);
        if (d.yaw != null) look(d.id, d.yaw, d.pitch, t, null);
        trackFall(p, t, abs, ox, oy, oz, gap);
        if (p.y < oy && !abs) checkBridgeFall(p, t);
        if (p.clutchPend != null) checkClutchLanded(p, t);
        if (moved && (p.blindAt == 0 || t - p.blindAt >= 250)) { p.blindAt = t; checkBlindScaffold(p, t); }
    }

    /**
     * Hypixel /replay sends players as "not on the ground" nearly all the time. Only while
     * watching a replay, standing is worked out: feet exactly on a block's top with a solid block
     * under their hitbox. Live games keep Hypixel's own flag.
     */
    private boolean standing(Player p) {
        if (!inferGround || Math.abs(p.y - Js.round(p.y)) > 0.001) return false;
        int y = (int) Js.round(p.y) - 1;
        World w = world;
        return w.solidAt(fl(p.x - 0.3), y, fl(p.z - 0.3)) || w.solidAt(fl(p.x - 0.3), y, fl(p.z + 0.3))
                || w.solidAt(fl(p.x + 0.3), y, fl(p.z - 0.3)) || w.solidAt(fl(p.x + 0.3), y, fl(p.z + 0.3));
    }

    private void look(int id, Double yawIn, Double pitchIn, double t, Boolean onGround) {
        Player p = players.get(id);
        if (p == null) return;
        double yaw = yawIn, pitch = pitchIn == null ? p.pitch : pitchIn;
        boolean changed = yaw != p.yaw || pitch != p.pitch;
        p.yaw = yaw; p.pitch = pitch;
        if (onGround != null) { p.onGround = onGround || standing(p); if (p.clutchPend != null) checkClutchLanded(p, t); }
        // Body look and head rotation for one update come in together: keep one entry.
        Rot lr = p.rots.isEmpty() ? null : p.rots.get(p.rots.size() - 1);
        if (lr != null && t - lr.t <= 5) { lr.yaw = yaw; lr.pitch = pitch; }
        else { p.rots.add(new Rot(t, yaw, pitch)); if (p.rots.size() > 80) p.rots.remove(0); }
        if (changed) stasisLife(p, t, "look");
        if (changed && !p.swings.isEmpty()) checkAura(p, t);
        if (p.swingQ != null && !p.swingQ.isEmpty()) checkDisplaceSwings(p);
    }

    private void meta(Ev d, double t) {
        Player p = players.get(d.id);
        if (p == null || d.flags == null) return;
        int f = d.flags, old = p.flags;
        p.flags = f;
        boolean sneak = (f & 0x02) != 0, sprint = (f & 0x08) != 0, use = (f & 0x10) != 0;
        // Invisible: a dead player waiting to respawn or spectating, or an invisibility potion.
        if ((f & 0x10) != 0 && !p.use) p.useOn = t;
        if ((f & 0x10) == 0 && p.use) p.lastUse = new LastUse(t, t - (p.useOn != 0 ? p.useOn : t));
        boolean invis = (f & 0x20) != 0;
        if (invis && !p.invis) invisOn(p, t);
        if (!invis && p.invis) p.invisKind = null;
        p.invis = invis;
        // (Only a packet with nothing but the flags means a toggle.)
        if (f == old && p.metaSeen && !Boolean.FALSE.equals(d.only0)) {
            // Toggled and back inside one server tick, unless these come every tick.
            double prev = p.lastSameAt != 0 ? p.lastSameAt : -1e9;
            p.lastSameAt = t;
            if (t - prev < 160) {
                p.streamUntil = t + 300;
                p.unblocks.removeIf(u -> u.ms == 0 && t - u.t < 500);
                // (A stream: the crouch wasn't split either. It's one, from where it began.)
                List<Crouch> split = new ArrayList<>();
                for (Crouch c : p.crouches) if (c.split && t - c.t < 500) split.add(c);
                if (!split.isEmpty()) {
                    p.crouches.removeAll(split);
                    if (p.sneak) { p.sneakStart = split.get(0).t - split.get(0).ms; p.sneakEdge = split.get(0).edge; }
                }
            } else if (t > p.streamUntil) {
                if (p.use && SWORDS.contains(p.held)) unblock(p, t, 0);
                // While sneaking, the same flags mean they stood up and crouched again.
                else if (p.sneak) {
                    crouch(p, t, t - p.sneakStart);
                    p.crouches.get(p.crouches.size() - 1).split = true;
                    p.sneakStart = t; p.sneakEdge = edgeTicks(p, t);
                }
            }
        }
        p.metaSeen = true;
        if (sneak && !p.sneak) { p.sneakStart = t; p.sneakEdge = edgeTicks(p, t); }
        if (!sneak && p.sneak) crouch(p, t, t - p.sneakStart);
        if (use && !p.use && p.useEnd != 0 && SWORDS.contains(p.held)) unblock(p, t, t - p.useEnd);
        if (use && !p.use && SWORDS.contains(p.held)) bhBlock(p, t);
        if (!use && p.use) p.useEnd = t;
        if (use && !p.use) { p.useStart = t; p.useItem = p.held; p.useMeta = p.heldMeta; }
        // Sprinting and using an item at once: the game stops your sprint the moment you use one.
        if (use && sprint) { if (p.sprintUseFrom == 0) p.sprintUseFrom = t; } else p.sprintUseFrom = 0;
        p.sneak = sneak; p.sprint = sprint; p.use = use;
    }

    private void equip(Ev d, double t) {
        Player p = players.get(d.id);
        if (p == null || d.slot != 0) return;
        int id = d.itemId == null ? -1 : d.itemId;
        if (id != p.held) {
            p.heldChanged = t;
            if (p.heldHistory == null) p.heldHistory = new ArrayList<>();
            Held h = new Held(t, id, p.held);
            p.heldHistory.add(h);
            if (p.heldHistory.size() > 30) p.heldHistory.remove(0);
            autoToolEquip(p, h, t);
        }
        p.held = id; p.heldMeta = d.meta;
    }

    private void hurt(int id, double t) {
        Player p = players.get(id);
        if (p == null) return;
        if (t - p.hurtAt < 40) return;
        // Only the living get hurt: invisible and hit is an invisibility potion.
        if (p.invis && !"dead".equals(p.invisKind) && t - p.invisSince >= 300) p.invisKind = "potion";
        // Fall damage hurts but doesn't push them anywhere, so it isn't a knock.
        boolean fall = fallHurt(p, t);
        if (!fall) p.knockAt = t;
        if (p.hurts == null) p.hurts = new ArrayList<>();
        p.hurts.add(new Hurt(t, fall));
        if (p.hurts.size() > 30) p.hurts.remove(0);
        startJumpReset(p, t, fall);
        p.hurtAt = t; p.fall = null;
    }

    // ---------- invisible players ----------
    /** Dead (respawning / spectating) or out of the game: their checks are off. */
    boolean hidden(Player p) { return p.invis && !"potion".equals(p.invisKind); }

    private void invisOn(Player p, double t) {
        p.invisSince = t; p.invisY = p.y; p.invisKind = null;
        if (p.gamemode == 3) { p.invisKind = "dead"; return; }
        InvisEff e = p.invisEff;
        if (e != null && Math.abs(t - e.t) < 1500) { p.invisKind = e.dur > 1200 ? "dead" : "potion"; return; }
        LastUse u = p.lastUse;
        if (u != null && t - u.end <= 2500 && u.ms >= 1400 && u.ms <= 1900 && t - p.hurtAt > 1500) p.invisKind = "potion";
    }

    /** Floating up to the spectator spot (or teleported up there): dead. */
    private void invisMove(Player p, double t) { if (p.y >= p.invisY + 15) p.invisKind = "dead"; }

    private void effect(Ev d, double t) {
        Player p = players.get(d.id);
        if (p == null || d.effectId != 14) return;   // invisibility
        p.invisEff = new InvisEff(t, d.duration);
        if (p.invis) p.invisKind = d.duration > 1200 || "dead".equals(p.invisKind) ? "dead" : "potion";
    }

    // ---------- helpers ----------
    /** Last known position at time t (from the track). */
    Pos posAt(Player p, double t) {
        for (int i = p.track.size() - 1; i >= 0; i--) if (p.track.get(i).t <= t) return p.track.get(i);
        if (!p.track.isEmpty()) return p.track.get(0);
        return new Pos(Double.NaN, p.x, p.y, p.z, p.onGround);
    }

    Rot rotAt(Player p, double t) {
        for (int i = p.rots.size() - 1; i >= 0; i--) if (p.rots.get(i).t <= t + 5) return p.rots.get(i);
        return new Rot(0, p.yaw, p.pitch);
    }

    private double recentSwing(Player p, double t, double before, double after) {
        for (int i = p.swings.size() - 1; i >= 0; i--) {
            double s = p.swings.get(i);
            if (s < t - before) break;
            if (s <= t + after) return s;
        }
        return 0;
    }

    private boolean nearExplosion(Player p, double t, double ms, double r) {
        for (Explosion e : explosions) if (t - e.t < ms && hypot(e.x - p.x, e.y - p.y, e.z - p.z) < r) return true;
        return false;
    }

    private boolean nearExplosion(Player p, double t, double ms) { return nearExplosion(p, t, ms, 9); }

    private double speedMul(Player p, double t) { return 1 + 0.2 * (p.speedAmp > 0 ? p.speedAmp : 0); }

    private static final double[] FEET = {-0.3, 0.3};
    /** Feet for "could they be standing here": positions come in 1/32 steps, so someone on the very edge can show up to 1/32 past it. */
    private static final double[] STAND = {-0.3 - 1 / 32.0 - 0.001, 0.3 + 1 / 32.0 + 0.001};

    /** Anything solid under the 0.6-wide feet within {@code depth} blocks (or an unknown chunk). */
    private boolean supportBelow(double x, double y, double z, double depth) {
        World w = world;
        for (double ox : STAND) for (double oz : STAND) {
            int bx = fl(x + ox), bz = fl(z + oz);
            if (!w.known(bx, bz)) return true;
            for (int yy = fl(y - 0.001); yy >= fl(y - depth); yy--) if (w.solidAt(bx, yy, bz)) return true;
        }
        return false;
    }

    /** Nothing under them for {@code depth} blocks (blocks placed since {@code placedSince} don't count; NaN: none). */
    private boolean voidBelow(double x, double y, double z, double depth, double placedSince) {
        World w = world;
        for (double ox : FEET) for (double oz : FEET) {
            int bx = fl(x + ox), bz = fl(z + oz);
            if (!w.known(bx, bz)) return false;
            for (int yy = fl(y - 0.001); yy >= fl(y - depth); yy--) {
                if (!w.solidAt(bx, yy, bz)) continue;
                if (!Double.isNaN(placedSince)) {
                    Double at = placedAt.get(bkey(bx, yy, bz));
                    if (at != null && at >= placedSince) continue;
                }
                return false;
            }
        }
        return true;
    }

    private boolean voidBelow(double x, double y, double z, double depth) { return voidBelow(x, y, z, depth, Double.NaN); }

    /** A block (or unknown ground) within a block under the feet: one placed after {@code placedBefore} doesn't count, one that went after {@code goneSince} does. */
    private boolean couldStand(double x, double y, double z, double placedBefore, double goneSince) {
        World w = world;
        for (double ox : STAND) for (double oz : STAND) {
            int bx = fl(x + ox), bz = fl(z + oz);
            if (!w.known(bx, bz)) return true;
            for (int yy = fl(y - 0.001); yy >= fl(y - 1.0); yy--) {
                long k = bkey(bx, yy, bz);
                int s = w.get(bx, yy, bz);
                if (s > 0 && solid(s)) { Double at = placedAt.get(k); if (at == null || at <= placedBefore) return true; }
                Double gone = clearedAt.get(k);
                if (gone != null && gone >= goneSince) return true;
            }
            int under = w.get(bx, fl(y - 0.6), bz);
            if (under > 0 && TALL.contains(under >> 4)) return true;   // a fence or wall (1.5 high)
        }
        return false;
    }

    /** Lag: a long pause in their updates, or updates arriving bunched together. */
    private boolean laggy(Player p, double from, double to) {
        int bunched = 0;
        for (Pos e : p.track) {
            if (e.t < from - 300 || e.t > to) continue;
            if (e.gap > 250) return true;
            if (e.gap < 20 && ++bunched >= 2) return true;
        }
        return false;
    }

    /** A lag stall overlapping [from, to] (or ending just before it). */
    boolean stalled(double from, double to) {
        for (Stall s : stalls) if (s.to >= from - 300 && s.from <= to) return true;
        return false;
    }

    private static final double[] WEB_DY = {0, 1, -1}, WEB_BODY = {-1, 0, 1, 1.8}, WEB_O = {-0.6, 0, 0.6}, CLIMB_O = {-0.31, 0.31};

    /**
     * A cobweb anywhere along their body: in a web you sink about 0.08 block a second and look like
     * you hang still, until even your head is out of it (2.8 blocks per web). A web broken at or
     * after {@code since} counts too (NaN: only ones there now).
     */
    private boolean webNear(double x, double y, double z, double since) {
        for (double dy : WEB_BODY) for (double ox : WEB_O) for (double oz : WEB_O) {
            int bx = fl(x + ox), by = fl(y + dy), bz = fl(z + oz);
            int s = world.get(bx, by, bz);
            if (s > 0 && (s >> 4) == WEB) return true;
            if (!Double.isNaN(since)) { Double at = webGoneAt.get(bkey(bx, by, bz)); if (at != null && at >= since) return true; }
        }
        return false;
    }

    private boolean webNear(double x, double y, double z) { return webNear(x, y, z, Double.NaN); }

    /** Water, lava, a web, a ladder, a vine or soul sand at them (NaN before: any; else only ones there by then). */
    private boolean climbOrSlow(double x, double y, double z, double before) {
        World w = world;
        for (double dy : WEB_DY) for (double ox : CLIMB_O) for (double oz : CLIMB_O) {
            int bx = fl(x + ox), by = fl(y + dy), bz = fl(z + oz);
            int s = w.get(bx, by, bz);
            if (!(s > 0 && CLIMB_OR_SLOW.contains(s >> 4))) continue;
            // (Water a teammate put there after `before` doesn't count.)
            if (!Double.isNaN(before)) { Double at = slowAt.get(bkey(bx, by, bz)); if (at != null && at > before) continue; }
            return true;
        }
        return false;
    }

    private boolean climbOrSlow(double x, double y, double z) { return climbOrSlow(x, y, z, Double.NaN); }

    // Tower: rises a block every ~3 ticks without ever coming back down, placing a block under
    // their feet each time. A jump by hand rises at most 0.42 a tick and comes down onto each block.
    private void checkTower(Player p, double t, double gap, double dy) {
        Cfg c = cfg;
        double ticks = Math.max(1, Js.round(gap / 50));
        if (dy < -0.04 || gap > 400) { p.climb = null; return; }
        if (dy <= 0 && p.climb == null) return;
        Climb cl = p.climb;
        if (cl == null) { cl = p.climb = new Climb(); cl.t0 = t - gap; cl.y0 = p.y - dy; }
        if (dy > 0) cl.step = Math.max(cl.step, dy / ticks);
        double rise = p.y - cl.y0, ms = t - cl.t0;
        if (rise < c.towerRise || cl.at != 0) return;
        double rate = rise / ms * 1000;
        if (rate < c.towerRate || cl.step > 0.45) return;
        if (p.towerAt != 0 && t - p.towerAt < 5000) return;
        if (t - p.hurtAt < 1500 || nearExplosion(p, t, 2000) || stalled(cl.t0, t)) return;
        if (climbOrSlow(p.x, p.y, p.z)) return;
        if (t < p.towerUntil) return;   // pop-up tower item
        int blocks = 0;
        for (Place b : p.places) if (b.t >= cl.t0 - 100 && b.t <= t + 50 && b.under) blocks++;
        if (blocks < Math.floor(rise) - 1) return;
        cl.at = t; p.towerAt = t;
        add(p, "Scaffold", 2, "towered up " + fixed(rise, 1) + " blocks in " + fixed(ms / 1000, 2) + "s (" + fixed(rate, 1) + " blocks/s) without coming down between blocks - jumping by hand tops out at about 2.5 blocks/s", t, c.keepYVL);
    }

    // ---------- violations ----------
    /** Every score step, for comparing with the proxy's checks (the bench). */
    interface Trace { void add(Player p, String check, double amount, String reason, double t, double limit); }
    Trace trace;

    // Kill Aura and KB Displace read the same head snaps: once one of them has flagged, the other
    // stays quiet for a few seconds.
    private boolean displacedLately(Player p, double t) { return p.displaceFlagAt != 0 && t - p.displaceFlagAt < cfg.fightOverlapMs; }
    void addDisplace(Player p, double amount, String reason, double t) {
        if (p.auraAt != 0 && t - p.auraAt < cfg.fightOverlapMs) return;
        if (p.vl("Displace") + amount >= cfg.displaceVL) p.displaceFlagAt = t;   // only a flag mutes Kill Aura
        add(p, "Displace", amount, reason, t, cfg.displaceVL);
    }

    void add(Player p, String check, double amount, String reason, double t, double limit) {
        if (trace != null) trace.add(p, check, amount, reason, t, limit);
        double v = p.vl(check) + amount;
        p.vl.put(check, v);
        Double cnt = p.count.get(check);
        p.count.put(check, (cnt == null ? 0 : cnt) + 1);
        if (reason != null && !reason.isEmpty()) p.why.put(check, reason);
        double gap = check.equals("Eagle") ? cfg.eagleAlertGapMs : cfg.alertGapMs;
        Double at = p.alertAt.get(check);
        if (v >= limit && (at == null || at == 0 || t - at >= gap)) {
            p.alertAt.put(check, t);
            flags.flag(p, check, Js.round(v * 10) / 10, p.why.get(check), t);
        }
    }

    private void cool(Player p, String check, double amount) {
        Double v = p.vl.get(check);
        if (v != null && v != 0 && !Double.isNaN(v)) p.vl.put(check, Math.max(0, v - amount));
    }

    // Eagle points wait 1 s before they count: walking off the end of the bridge into the void
    // right after is a hand (the module stops them at the edge), and then they're dropped.
    private void addEagle(Player p, double amount, String reason, double t, double limit) {
        if (p.eaglePend == null) p.eaglePend = new ArrayList<>();
        p.eaglePend.add(new EaglePoint(amount, reason, t, limit));
        eagleWaiting.add(p);
        flushEagle(p, t);
    }

    private void flushEagle(Player p, double t) {
        while (!p.eaglePend.isEmpty() && t - p.eaglePend.get(0).t >= cfg.eagleWaitMs) {
            EaglePoint e = p.eaglePend.remove(0);
            // Eagle points fade between bridges (after 2 s without any).
            if (p.eagleLastAdd != 0 && cfg.eagleFadePerSec != 0) cool(p, "Eagle", Math.max(0, e.t - p.eagleLastAdd - cfg.eagleFadeAfterMs) / 1000 * cfg.eagleFadePerSec);
            p.eagleLastAdd = e.t;
            add(p, "Eagle", e.amount, e.reason, e.t, e.limit);
        }
    }

    // ---------- blocks: placements and breaks ----------
    private void block(int x, int y, int z, int state, double t) {
        int before = world.get(x, y, z);
        world.set(x, y, z, state);
        if (before == -1) return;
        boolean was = before > 0 && solid(before), now = state > 0 && solid(state);
        long k = bkey(x, y, z);
        if (!was && now) {
            pending.add(new Pending(x, y, z, state, t));
            placedAt.put(k, t);
        }
        if (was && !now) blockGone(x, y, z, before, t);
        if (state == 0 || (was && !now)) clearedAt.put(k, t);   // broken, or a placement the server took back
        if (before > 0 && (before >> 4) == WEB && (state >> 4) != WEB) webGoneAt.put(k, t);
        if (state > 0 && CLIMB_OR_SLOW.contains(state >> 4) && !(before > 0 && CLIMB_OR_SLOW.contains(before >> 4))) slowAt.put(k, t);
    }

    private void flushPending(double t) {
        // Wait one tick so a swing / held item sent with the placement is in.
        List<Pending> keep = new ArrayList<>();
        List<Pending> all = pending;
        for (Pending b : all) { if (t - b.t < 60 && t >= b.t) keep.add(b); else placed(b); }
        pending = keep;
    }

    /** Who placed it: the nearest player in reach who swung or holds that block. */
    private Player placer(Pending b) {
        double cx = b.x + 0.5, cy = b.y + 0.5, cz = b.z + 0.5;
        Player best = null;
        double bestScore = 1e9, second = 1e9;
        for (Player p : players.values()) {
            Pos pos = posAt(p, b.t);
            double d = hypot(pos.x - cx, pos.y + 1.5 - cy, pos.z - cz);
            if (d > 6) continue;
            double swung = recentSwing(p, b.t, 160, 80);
            boolean holds = isBlockItem(p.held) && p.held == (b.state >> 4);
            if (swung == 0 && !holds) continue;
            double score = d - (holds ? 1.5 : 0) - (swung != 0 ? 0.8 : 0);
            if (score < bestScore) { second = bestScore; bestScore = score; best = p; } else if (score < second) second = score;
        }
        if (self != null && b.t - selfPlaceAt < 250) {
            double d = hypot(self.x - cx, self.y + 1.5 - cy, self.z - cz);
            if (d < 6 && d - 2.3 < bestScore) return null;
        }
        return best;
    }

    private void placed(Pending b) {
        Player p = placer(b);
        if (p == null) return;
        stasisLife(p, b.t, "block");
        int id = b.state >> 4;
        if (id == LADDER) p.towerUntil = b.t + 4000;   // pop-up tower: its blocks come in a burst
        if (b.t < p.towerUntil) return;
        if (eggNear(b)) return;
        // Threw a bridge egg (egg in hand) a moment ago: its blocks aren't placed by hand.
        if (p.heldHistory != null) for (Held h : p.heldHistory) if ((h.id == 344 || h.prev == 344) && b.t - h.t < 3500 && b.t >= h.t) return;
        if (p.held == 344 && b.t - p.heldChanged < 3500) return;
        Pos pos = posAt(p, b.t);
        Rot rot = rotAt(p, b.t);
        double feetY = pos.y;
        boolean under = b.y <= Math.floor(feetY + 0.01) - 1 && b.y >= Math.floor(feetY) - 3
                && Math.abs(b.x + 0.5 - pos.x) <= 1.6 && Math.abs(b.z + 0.5 - pos.z) <= 1.6;
        boolean air = !pos.g && feetY - (b.y + 1) > 0.15;
        // Sits right on top of an older block (not one placed in the last 3 s): put onto an
        // existing bridge or floor, not bridging out. Keep-Y doesn't count it.
        Double belowAt = placedAt.get(bkey(b.x, b.y - 1, b.z));
        boolean onto = world.solidAt(b.x, b.y - 1, b.z) && !(belowAt != null && b.t - belowAt < 3000);
        Place pl = new Place();
        pl.t = b.t; pl.x = b.x; pl.y = b.y; pl.z = b.z; pl.state = b.state; pl.under = under; pl.air = air; pl.onto = onto;
        pl.feetY = feetY; pl.px = pos.x; pl.pz = pos.z; pl.yaw = rot.yaw; pl.pitch = rot.pitch; pl.sneak = p.sneak;
        p.places.add(pl);
        if (p.places.size() > 60) p.places.remove(0);
        checkEagle(p, b.t);
        checkSkippedShifts(p, pl);
        checkBlockIn(p, pl, pos);
        if (under) checkScaffold(p, pl);
        checkDefend(p, pl);
        checkClutch(p, pl);
        if (under && air) checkHitClutch(p, pl);
        checkSafewalk(p, pl);
        if (under && !air) { checkLockWindow(p, pl); checkRotJumps(p, pl); checkDoubleShift(p, pl); }
        checkFastPlace(p, pl);
        if (air) checkTelly(p, b.t);
    }

    private static <T> List<T> last(List<T> l, int n) { return l.subList(Math.max(0, l.size() - n), l.size()); }

    // Short locked bridge: the last 5 blocks backwards at 4+ b/s, head locked, no crouch.
    private void checkLockWindow(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        int N = c.lockN;
        List<Place> all = new ArrayList<>();
        for (Place b : p.places) if (b.under && !b.air) all.add(b);
        List<Place> w = last(all, N);
        if (w.size() < N || w.get(N - 1) != pl) return;
        for (int k = 1; k < N; k++) if (w.get(k).t - w.get(k - 1).t > 700 || w.get(k).y != w.get(0).y) return;
        double t0 = w.get(0).t;
        if (p.lockAt != 0 && t - p.lockAt < 3000) return;
        if (p.sneak) return;
        for (Crouch x : p.crouches) if (x.t >= t0 - 100) return;
        List<double[]> rs = new ArrayList<>();
        for (Rot r : p.rots) if (r.t >= t0 && r.t <= t) rs.add(new double[] {r.yaw, r.pitch});
        rs.add(new double[] {w.get(0).yaw, w.get(0).pitch});
        rs.add(new double[] {pl.yaw, pl.pitch});
        double y0 = rs.get(0)[0], ymin = 0, ymax = 0, pmin = 99, pmax = -99, ps = 0;
        for (double[] r : rs) {
            double d = wrap(r[0] - y0);
            ymin = Math.min(ymin, d); ymax = Math.max(ymax, d); pmin = Math.min(pmin, r[1]); pmax = Math.max(pmax, r[1]); ps += r[1];
        }
        if (ymax - ymin > c.lockYaw || pmax - pmin > c.lockPitch || ps / rs.size() < 70) return;
        double dx = pl.px - w.get(0).px, dz = pl.pz - w.get(0).pz, secs = (t - t0) / 1000;
        if (secs < 0.3) return;
        double speed = hypot(dx, dz) / secs;
        if (speed < c.lockSpeed * speedMul(p, t)) return;
        if (adiff(y0 + (ymin + ymax) / 2, yawTo(dx, dz)) < 110) return;
        if (recentlyPushed(p, t, 1500) || stalled(t0, t) || laggy(p, t0, t)) return;
        double bx = Math.abs(pl.x - w.get(0).x), bz = Math.abs(pl.z - w.get(0).z), diag = Math.min(bx, bz) / Math.max(1, Math.max(bx, bz));
        p.lockAt = t;
        add(p, "Scaffold", 1, "bridged backwards " + (diag >= 0.6 ? "diagonally " : "") + "at " + fixed(speed, 1) + " b/s for " + N + " blocks with the head locked (yaw " + fixed(ymax - ymin, 1) + ", pitch " + fixed(pmax - pmin, 1) + ") and no crouch", t, c.keepYVL);
    }

    // Double shift: on a diagonal bridge a hand lines up in the corner and places two blocks per
    // crouch; a module taps once per block.
    private void checkDoubleShift(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        DsRun R = p.dsRun;
        if (R == null || t - R.last.t > 700 || R.first.y != pl.y) { R = p.dsRun = new DsRun(); R.first = pl; R.last = pl; }
        R.n++; R.last = pl;
        if (R.done || R.n < c.dsMinBlocks) return;
        Place f = R.first;
        double bx = Math.abs(pl.x - f.x), bz = Math.abs(pl.z - f.z);
        if (Math.min(bx, bz) / Math.max(1, Math.max(bx, bz)) < c.dsDiag) return;
        List<Crouch> cr = new ArrayList<>();
        if (p.dsCr != null) for (Crouch x : p.dsCr) if (x.t >= f.t - 150 && x.t <= t + 150 && x.ms < 1500) cr.add(x);
        if (cr.size() < R.n * c.dsPerBlock) return;
        double[] ms = new double[cr.size()];
        for (int i = 0; i < ms.length; i++) ms[i] = cr.get(i).ms;
        Arrays.sort(ms);
        double med = ms[ms.length >> 1];
        if (med > c.dsMaxMedMs) return;
        double secs = (t - f.t) / 1000, speed = hypot(pl.px - f.px, pl.pz - f.pz) / Math.max(0.1, secs);
        if (speed < c.dsMinSpeed * speedMul(p, t)) return;
        if (stalled(f.t, t) || laggy(p, f.t, t)) return;
        R.done = true;
        addEagle(p, c.eagleVL, "double shifted on a diagonal bridge: crouched " + cr.size() + " times in " + R.n + " blocks (median " + num(med) + " ms) - people lined up in the corner place two blocks per crouch", t, c.eagleVL);
    }

    // Randomised scaffold rotations: the head jumping 60+ deg in one update on half the blocks
    // or more of a ground bridge.
    private void checkRotJumps(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        RjRun R = p.rjRun;
        if (R == null || t - R.last > 700 || R.y != pl.y) { R = p.rjRun = new RjRun(); R.t0 = t; R.last = t; R.y = pl.y; }
        double prev = R.prevYaw;
        for (Rot r : p.rots) {
            if (!(r.t > R.last && r.t <= t)) continue;
            if (!Double.isNaN(prev) && Math.abs(wrap(r.yaw - prev)) >= c.rjDeg) R.jumps++;
            prev = r.yaw; R.ps += r.pitch; R.np++;
        }
        R.prevYaw = !Double.isNaN(prev) ? prev : pl.yaw;
        R.n++; R.last = t;
        if (R.done || R.jumps < c.rjMin || R.jumps < R.n * c.rjPerBlock) return;
        if (R.np != 0 && R.ps / R.np < 50) return;
        if (stalled(R.t0, t) || laggy(p, R.t0, t)) return;
        R.done = true;
        add(p, "Scaffold", 1, "bridged " + R.n + " blocks with the head jumping " + num(c.rjDeg) + "+ deg in one update " + R.jumps + " times", t, c.keepYVL);
    }

    // Legit Telly (Unfair): replays one recorded loop of head turns every jump. A hand turning
    // round for each jump never repeats itself to within a couple of degrees.
    private void checkTelly(Player p, double t) {
        Cfg c = cfg;
        if (p.tellyLook != 0 && t - p.tellyLook < 1000) return;
        if (p.tellyAt != 0 && t - p.tellyAt < 8000) return;
        double from = t - c.tellyWindow;
        int air = 0;
        for (Place b : p.places) if (b.t >= from && b.air) air++;
        if (air < c.tellyPlaces) return;
        if (p.rots.isEmpty() || p.rots.get(0).t > from || stalled(from, t)) return;
        p.tellyLook = t;
        List<Double> ysL = new ArrayList<>(), psL = new ArrayList<>();
        boolean hasPrev = false;
        double prev = 0, acc = 0;
        for (double k = from; k <= t; k += 50) {
            Rot r = rotAt(p, k);
            acc = !hasPrev ? 0 : acc + wrap(r.yaw - prev);
            prev = r.yaw; hasPrev = true;
            ysL.add(acc); psL.add(r.pitch);
        }
        int n = ysL.size();
        double[] ys = new double[n], ps = new double[n];
        for (int i = 0; i < n; i++) { ys[i] = ysL.get(i); ps[i] = psL.get(i); }
        double range = max(ys, 0, n) - min(ys, 0, n);
        if (range < c.tellyTurn) return;
        double best = 1e9;
        int bestL = 0;
        for (int L = 8; L * 3 <= n; L++) {
            double sum = 0;
            for (int k = 0; k + L < n; k++) sum += Math.abs(wrap(ys[k + L] - ys[k])) + Math.abs(ps[k + L] - ps[k]);
            double d = sum / (n - L);
            if (d < best) { best = d; bestL = L; }
        }
        if (best > c.tellyRepeat) return;
        // The head has to really turn in every loop: a head held still repeats "perfectly" too.
        for (int k = 0; k + bestL <= n; k += bestL) {
            int end = Math.min(n, k + bestL + 1);
            if (max(ys, k, end) - min(ys, k, end) < c.tellyTurn / 2) return;
        }
        p.tellyAt = t;
        add(p, "Scaffold", 2, "telly bridged with the exact same head turns every " + bestL + " ticks (off by only " + fixed(best, 1) + "° on average, turning " + num(Js.round(range)) + "°) - a replayed loop, hands vary far more", t, c.keepYVL);
    }

    private static double max(double[] a, int from, int to) {
        double m = Double.NEGATIVE_INFINITY;
        for (int i = from; i < to; i++) if (a[i] > m || Double.isNaN(a[i])) m = a[i];
        return m;
    }

    private static double min(double[] a, int from, int to) {
        double m = Double.POSITIVE_INFINITY;
        for (int i = from; i < to; i++) if (a[i] < m || Double.isNaN(a[i])) m = a[i];
        return m;
    }

    // No-shift scaffold by movement: 3 s at 3.5+ b/s, steeply down the whole time, never
    // crouching, flat, blocks going down all the way, and either facing straight back or the
    // head wandering 40+ deg while not facing forward.
    private void checkBlindScaffold(Player p, double t) {
        Cfg c = cfg;
        double t0 = t - c.blindMs;
        if (!isBlockItem(p.held) || p.sneak || (p.blindFlagAt != 0 && t - p.blindFlagAt < 5000)) return;
        for (Crouch x : p.crouches) if (x.t >= t0) return;
        List<Pos> tr = new ArrayList<>();
        for (Pos e : p.track) if (e.t >= t0 && e.t <= t) tr.add(e);
        if (tr.size() < 10) return;
        for (Pos e : tr) if (e.tp) return;
        if (tr.get(0).t - t0 > 300) return;
        Pos a = tr.get(0), b = tr.get(tr.size() - 1);
        double dx = b.x - a.x, dz = b.z - a.z, net = hypot(dx, dz), secs = (b.t - a.t) / 1000;
        if (secs < c.blindMs / 1000 - 0.4 || net / secs < c.blindSpeed) return;
        double path = 0, low = a.y, high = a.y;
        for (int i = 1; i < tr.size(); i++) {
            path += hypot(tr.get(i).x - tr.get(i - 1).x, tr.get(i).z - tr.get(i - 1).z);
            low = Math.min(low, tr.get(i).y); high = Math.max(high, tr.get(i).y);
        }
        // Flat only: jump-bridging up a staircase needs no shift.
        if (net < 0.85 * path || low < a.y - 0.5 || b.y > a.y + 0.6) return;
        int seen = 0, swings = 0;
        boolean blind = true;
        for (Place x : p.places) { if (x.t >= t0 && x.t <= t) seen++; if (x.t >= t0 - 1000) blind = false; }
        for (double s : p.swings) if (s >= t0 && s <= t) swings++;
        if (blind ? swings < c.blindSwings : seen < c.blindSwings) return;
        List<double[]> rs = new ArrayList<>();
        for (Rot r : p.rots) if (r.t >= t0 && r.t <= t) rs.add(new double[] {r.yaw, r.pitch});
        rs.add(new double[] {p.yaw, p.pitch});
        double mx = dx / net, mz = dz / net;
        int back = 0, notFwd = 0;
        double ylo = 0, yhi = 0, y0 = rs.get(0)[0];
        for (double[] r : rs) {
            if (r[1] < c.blindPitch) return;
            double fx = -StrictMath.sin(r[0] * Math.PI / 180), fz = StrictMath.cos(r[0] * Math.PI / 180), dot = fx * mx + fz * mz;
            if (dot <= -c.blindBack) back++;
            if (dot <= 0.3) notFwd++;
            double w = wrap(r[0] - y0);
            ylo = Math.min(ylo, w); yhi = Math.max(yhi, w);
        }
        boolean straight = back >= 0.9 * rs.size(), wander = yhi - ylo >= c.blindWander && notFwd >= 0.9 * rs.size();
        if (!straight && !wander) return;
        p.blindFlagAt = t;
        String what = blind ? "out of our view (none of their blocks reach us), swinging with blocks " + swings + " times" : seen + " blocks";
        String head = straight ? "facing straight back" : "their head wandering " + num(Js.round(yhi - ylo)) + "° sideways";
        add(p, "Scaffold", c.blindVL, "bridged " + what + " in " + fixed(secs, 1) + "s at " + fixed(net / secs, 1) + " b/s, looking straight down, " + head + ", without crouching once - at that pace hands shift at every block", t, c.blindVL);
    }

    // Auto block-in: walls around their own body placed one per tick, turning to a new side
    // between two ticks. By hand a new side needs a turn of the head first: 2+ ticks.
    private void checkBlockIn(Player p, Place pl, Pos pos) {
        Cfg c = cfg;
        double t = pl.t;
        int fx = fl(pos.x), fy = fl(pos.y + 0.01), fz = fl(pos.z);
        int dx = pl.x - fx, dy = pl.y - fy, dz = pl.z - fz;
        if (checkBlockInRing(p, pl, pos, fy)) return;
        // Some modules also fill the foot of each wall, one below the floor: part of that side
        // for the turn timing, never walls.
        boolean low = Math.abs(dx) + Math.abs(dz) == 1 && dy == -1;
        boolean side = Math.abs(dx) + Math.abs(dz) == 1 && (dy == 0 || dy == 1);
        boolean top = dx == 0 && dz == 0 && dy == 2;
        if (!side && !top && !low) return;
        String cell = fx + "," + fz;   // (not the height: falling while walling in moves their feet down a block)
        List<ShellE> L = new ArrayList<>();
        if (p.shell != null) for (ShellE e : p.shell) if (t - e.t <= 1000 && e.cell.equals(cell)) L.add(e);
        p.shell = L;
        L.add(new ShellE(t, cell, top ? "top" : dx + "," + dz, low));
        if (low) return;
        if (p.blockInAt != 0 && t - p.blockInAt < 3000) return;
        List<ShellE> win = new ArrayList<>();
        for (ShellE e : L) if (t - e.t <= c.blockInMs) win.add(e);
        int quick = 0;
        for (int i = 1; i < win.size(); i++) if (!win.get(i).dir.equals(win.get(i - 1).dir) && win.get(i).t - win.get(i - 1).t <= 75) quick++;
        // (Spread over 2+ ticks: lag can bunch up blocks placed by hand.)
        int walls = 0;
        for (ShellE e : win) if (!e.low) walls++;
        if (walls >= c.blockInMin && quick >= c.blockInQuickTurns && t - win.get(0).t >= 100) {
            p.blockInAt = t;
            add(p, "AutoBlockIn", 2, "blocked themselves in with " + walls + " blocks in " + fixed((t - win.get(0).t) / 1000, 2) + "s, turning to a new side between two ticks " + quick + " times (by hand a new side takes 2+ ticks)", t, c.blockInVL);
            return;
        }
        // Block In modules that turn smoothly (a fixed number of degrees a tick, randomised a
        // little) instead of snapping: an even, machine-steady turn from one side to the next.
        List<ShellE> W = new ArrayList<>();
        for (ShellE e : L) if (!e.low) W.add(e);
        ShellE a = W.size() >= 2 ? W.get(W.size() - 2) : null;
        if (a != null && !a.dir.equals(W.get(W.size() - 1).dir) && t - a.t <= 800) {
            List<Rot> rs = new ArrayList<>();
            for (Rot r : p.rots) if (r.t > a.t - 5 && r.t <= t + 5) rs.add(r);
            List<Double> steps = new ArrayList<>();
            for (int i = 1; i < rs.size(); i++) {
                double dt = (rs.get(i).t - rs.get(i - 1).t) / 50;
                if (dt >= 0.5 && dt <= 1.5) steps.add(Math.abs(wrap(rs.get(i).yaw - rs.get(i - 1).yaw)) + Math.abs(rs.get(i).pitch - rs.get(i - 1).pitch));
            }
            List<Double> mv = new ArrayList<>();
            for (double x : steps) if (x >= 3 && x <= 40) mv.add(x);
            if (mv.size() >= 3 && mv.size() >= steps.size() - 2) {
                double m = 0;
                for (double x : mv) m += x;
                m /= mv.size();
                double v = 0;
                for (double x : mv) v += StrictMath.pow(x - m, 2);
                double sd = Math.sqrt(v / mv.size());
                if (sd / m <= c.blockInSteady) {
                    List<Double> rt = new ArrayList<>();
                    if (p.robotTurns != null) for (double x : p.robotTurns) if (t - x <= 2500) rt.add(x);
                    rt.add(t);
                    p.robotTurns = rt;
                }
            }
        }
        int robot = 0;
        if (p.robotTurns != null) for (double x : p.robotTurns) if (t - x <= 2500) robot++;
        if (robot >= 2 && W.size() >= 4 && distinctDirs(W) >= 3) {
            p.blockInAt = t;
            add(p, "AutoBlockIn", 2, "blocked themselves in with " + W.size() + " blocks, turning from side to side " + robot + " times at a machine-steady speed (hands flick there unevenly)", t, c.blockInVL);
            return;
        }
        List<ShellE> fast = new ArrayList<>();
        for (ShellE e : W) if (t - e.t <= c.blockInFastMs) fast.add(e);
        if (fast.size() >= c.blockInFast && distinctDirs(fast) >= 3) {
            p.blockInAt = t;
            add(p, "AutoBlockIn", 1, "placed " + fast.size() + " blocks around themselves in " + fixed((t - fast.get(0).t) / 1000, 1) + "s", t, c.blockInVL);
        }
    }

    private static int distinctDirs(List<ShellE> l) {
        Set<String> s = new HashSet<>();
        for (ShellE e : l) s.add(e.dir);
        return s.size();
    }

    // A burst of blocks right round the body, counting every cell their hitbox touches, at feet
    // and head height plus the top: 5+ in 0.3 s on 3+ sides, while staying put.
    boolean checkBlockInRing(Player p, Place pl, Pos pos, int fy) {
        Cfg c = cfg;
        double t = pl.t;
        int[] xs = {fl(pos.x - 0.3), fl(pos.x + 0.3)}, zs = {fl(pos.z - 0.3), fl(pos.z + 0.3)};
        boolean inX = xs[0] == pl.x || xs[1] == pl.x, inZ = zs[0] == pl.z || zs[1] == pl.z;
        boolean nearX = Math.abs(pl.x - xs[0]) <= 1 || Math.abs(pl.x - xs[1]) <= 1, nearZ = Math.abs(pl.z - zs[0]) <= 1 || Math.abs(pl.z - zs[1]) <= 1;
        int dy = pl.y - fy;
        boolean body = nearX && nearZ && !(inX && inZ) && (dy == 0 || dy == 1);
        boolean top = inX && inZ && dy == 2;
        if (!body && !top) return false;
        String spot = pl.x + "," + pl.y + "," + pl.z;
        String dir = top ? "top" : Integer.signum(pl.x - fl(pos.x)) + "," + Integer.signum(pl.z - fl(pos.z));
        // The side of the hitbox it walls off (a block off a corner: both, e.g. "EN").
        String face = top ? "top" : (pl.x < xs[0] ? "W" : "") + (pl.x > xs[1] ? "E" : "") + (pl.z < zs[0] ? "N" : "") + (pl.z > zs[1] ? "S" : "");
        List<RingE> R = new ArrayList<>();
        if (p.ring != null) for (RingE e : p.ring) if (t - e.t <= c.blockInRingMs && !e.spot.equals(spot)) R.add(e);
        p.ring = R;
        R.add(new RingE(t, spot, dir, face, pos.x, pos.z));
        if (p.blockInAt != 0 && t - p.blockInAt < 3000) return false;
        Set<String> dirs = new HashSet<>();
        for (RingE e : R) dirs.add(e.dir);
        int sides = dirs.size();
        if (R.size() < c.blockInRing || sides < c.blockInRingSides || stalled(R.get(0).t - 300, t)) return false;
        // At least two real sides (or a side and the top): a row of blocks spammed in front of them,
        // across the cells they stand over plus its corners, is one side, however many cells.
        Set<String> faces = new HashSet<>();
        for (RingE e : R) if (e.face.length() == 1 || e.face.equals("top")) faces.add(e.face);
        if (faces.size() < 2) return false;
        // They have to stay put: walking away while walling off behind them puts each block next
        // to the body as they pass. A block-in is round one spot.
        for (RingE e : R) if (hypot(e.px - pos.x, e.pz - pos.z) > c.blockInRingMove) return false;
        p.blockInAt = t;
        add(p, "AutoBlockIn", 2, "placed " + R.size() + " blocks right round their body in " + fixed((t - R.get(0).t) / 1000, 2) + "s on " + sides + " sides (by hand that takes about a second)", t, c.blockInVL);
        return true;
    }

    // Auto tool: the tool comes into their hand on the very tick they start mining, and goes
    // straight back to what they held once the block breaks.
    private void checkAutoTool(Player p, double t) {
        // a switch onto a tool up to 10 ms before the dig started is the same tick too
        Held h = p.heldHistory != null && !p.heldHistory.isEmpty() ? p.heldHistory.get(p.heldHistory.size() - 1) : null;
        if (h != null && t - h.t <= 10 && t >= h.t && TOOLS.contains(h.id) && !TOOLS.contains(h.prev)) p.dig.toolIn = true;
    }

    private void autoToolEquip(Player p, Held h, double t) {
        Dig g = p.dig;
        Cfg c = cfg;
        // A different tool in hand a tick or two after a block broke, ready for the next block.
        Brk lb = p.breaks.isEmpty() ? null : p.breaks.get(p.breaks.size() - 1);
        if (TOOLS.contains(h.id) && lb != null && t - lb.t >= 0 && t - lb.t <= c.autoToolNextMs && (g == null || g.done || g.ended != 0)) p.toolNext = new ToolNext(t, h.id, lb);
        if (g == null) return;
        if (g.ended == 0 && TOOLS.contains(h.id) && !TOOLS.contains(h.prev) && t - g.t0 <= c.autoToolMs) g.toolIn = true;
        if (!TOOLS.contains(h.prev) || TOOLS.contains(h.id) || !g.toolIn || g.toolCounted) return;
        if (g.ended != 0 ? t - g.ended > c.autoToolBackMs : true) return;
        autoToolHit(p, g, t);
    }

    private void autoToolEnd(Player p, Dig g, double t) {
        // the swap back can arrive just before the crack-clear in the same tick
        Held h = p.heldHistory != null && !p.heldHistory.isEmpty() ? p.heldHistory.get(p.heldHistory.size() - 1) : null;
        if (g.toolIn && !g.toolCounted && h != null && t - h.t <= 10 && t >= h.t && TOOLS.contains(h.prev) && !TOOLS.contains(h.id) && h.t >= g.t0) autoToolHit(p, g, t);
    }

    // Auto tool while mining one block after another: the right tool for the NEXT block comes in
    // a tick or two after the last one broke, before they've started it.
    private void checkToolNext(Player p, Dig g, double t) {
        ToolNext n = p.toolNext;
        Cfg c = cfg;
        p.toolNext = null;
        if (n == null || t - n.t > 1000 || p.held != n.id || (n.after.x == g.x && n.after.y == g.y && n.after.z == g.z)) return;
        int prevKind = n.after.block > 0 ? n.after.block >> 4 : -1, kind = g.block > 0 ? g.block >> 4 : -1;
        if (kind == prevKind || !toolFits(n.id, g.block) || toolFits(n.id, n.after.block)) return;
        if (stalled(n.after.t - 200, t)) return;
        p.toolNextN++;
        if (p.toolNextMs == null) p.toolNextMs = new ArrayList<>();
        p.toolNextMs.add(n.t - n.after.t);
        if (p.toolNextN >= c.autoToolNextMin && !(p.autoToolAt != 0 && t - p.autoToolAt < 60000)) {
            p.autoToolAt = t;
            double mx = Double.NEGATIVE_INFINITY;
            for (double x : p.toolNextMs) mx = Math.max(mx, x);
            add(p, "AutoTool", 2, "switched to the right tool for the next block " + p.toolNextN + " times, each " + num(mx) + " ms or less after the last block broke (hands see the break first and switch 150 ms+ later)", t, c.autoToolVL);
        }
    }

    private void autoToolHit(Player p, Dig g, double t) {
        Cfg c = cfg;
        g.toolCounted = true;
        p.autoToolN++;
        if (p.autoToolN >= c.autoToolMin && !(p.autoToolAt != 0 && t - p.autoToolAt < 60000)) {
            p.autoToolAt = t;
            add(p, "AutoTool", 2, "switched to a tool on the same tick they started mining and straight back once it broke, " + p.autoToolN + " times (hands switch a tick or more early, and back later if at all)", t, c.autoToolVL);
        }
    }

    // Anti fireball: where a fireball is now. Hypixel sends where it started (and the odd
    // teleport), then only its velocity (1/8000 block a tick).
    private double[] fireballAt(Obj o, double t) {
        double[] last = o.path.get(o.path.size() - 1);
        double x = last[0], y = last[1], z = last[2], at = last[3];
        List<double[]> vh = o.vh != null ? o.vh : new ArrayList<>();
        for (int i = 0; i < vh.size(); i++) {
            double from = Math.max(at, vh.get(i)[2]), to = Math.min(t, i + 1 < vh.size() ? vh.get(i + 1)[2] : t);
            if (to <= from) continue;
            double k = (to - from) / 50 / 8000;
            x += vh.get(i)[0] * k; y += vh.get(i)[3] * k; z += vh.get(i)[1] * k;
        }
        return new double[] {x, y, z};
    }

    // A fireball was sent back (its direction flipped). In 1.8 a hit sends it the way the hitter
    // looks, so the hitter is whoever swung just now looking along its new path. The module snaps
    // the head there in one update; hands turn over several.
    private void fireballFlip(Obj o, double[] prev, double t) {
        Cfg c = cfg;
        double[] fp = fireballAt(o, t);
        double dir = yawTo(o.v[0], o.v[2]), came = yawTo(-prev[0], -prev[1]);
        for (Player p : players.values()) {
            if (hidden(p)) continue;
            boolean swung = false;
            for (double s : p.swings) if (t - s >= -20 && t - s <= 300) { swung = true; break; }
            if (!swung) continue;
            Pos ap = posAt(p, t);
            if (hypot(fp[0] - ap.x, fp[1] - ap.y - 1.6, fp[2] - ap.z) > c.fbReach) continue;
            List<Rot> rs = new ArrayList<>();
            for (Rot r : p.rots) if (r.t <= t + 20 && r.t >= t - c.fbSnapMs) rs.add(r);
            // the update that lands on the new path, and the one before it
            int k = -1;
            for (int i = rs.size() - 1; i >= 0; i--) if (adiff(rs.get(i).yaw, dir) <= c.fbAim) { k = i; break; }
            if (adiff(p.yaw, dir) > c.fbAim && k < 0) continue;
            if (k < 0) continue;
            Rot land = rs.get(k), before = k > 0 ? rs.get(k - 1) : rotAt(p, land.t - 10);
            if (land.t - before.t > 160) continue;
            double step = adiff(before.yaw, land.yaw), off = adiff(before.yaw, came);
            if (step < c.fbSnap || stalled(t - 1000, t)) continue;
            p.fbDeflects++;
            add(p, "AntiFireball", 1, "hit a fireball back right as their head snapped " + num(Js.round(step)) + "° onto it in one update" + (off >= 100 ? " (it was coming from behind them)" : "") + "; " + p.fbDeflects + " like this", t, c.fbVL);
            return;
        }
    }

    // Kill aura: the head snaps straight from one player in reach onto another and back, again
    // and again while swinging. Each update lands dead on a player.
    private static final double[] AIM_LAGS = {0, 50, 100, 150, 200, 250};

    private Player auraTarget(Player p, double yaw, double t, Pos ap) {
        // (Replays send positions about every 100 ms, so aim there is rougher.)
        Player best = null;
        double bd = inferGround ? cfg.auraAimReplay : cfg.auraAim;
        for (Near n : nearAt(p, t)) {
            Player q = n.q;
            // Their screen shows others up to ~250 ms late, so also try where the target was a little earlier.
            for (double lag : AIM_LAGS) {
                Pos qp = lag != 0 && q.track != null ? posAt(q, t - lag) : n.at;
                double d = hypot(qp.x - ap.x, qp.y - ap.y, qp.z - ap.z);
                if (d > cfg.auraReach || d < cfg.displaceMinDist) continue;
                double off = adiff(yaw, yawTo(qp.x - ap.x, qp.z - ap.z));
                if (off < bd) { bd = off; best = q; }
            }
        }
        return best;
    }

    /** A player the head points at within flick range. */
    private Player flickTarget(Player p, double yaw, double t) {
        Pos ap = posAt(p, t);
        Cfg c = cfg;
        for (Near n : nearAt(p, t)) {
            Pos qp = n.at;
            double d = hypot(qp.x - ap.x, qp.y - ap.y, qp.z - ap.z);
            if (d > c.auraFlickRange || d < c.displaceMinDist) continue;
            if (adiff(yaw, yawTo(qp.x - ap.x, qp.z - ap.z)) <= c.auraFlickAim) return n.q;
        }
        return null;
    }

    boolean sameTeam(Player a, Player q) {
        if (teams == null || "you".equals(q.name)) return false;
        try {
            String x = teams.teamOf(a), y = teams.teamOf(q);
            return x != null && !x.isEmpty() && x.equals(y);
        } catch (RuntimeException e) {
            return false;
        }
    }

    List<Near> nearAt(Player a, double t) {
        List<Near> near = new ArrayList<>();
        for (Player q : players.values()) if (q != a && !hidden(q)) near.add(new Near(q, posAt(q, t)));
        if (self != null && Math.abs(t - self.t) < 1500) {
            Pos sp = self;
            for (Pos e : selfTrack) if (Math.abs(e.t - t) < Math.abs(sp.t - t)) sp = e;
            near.add(new Near(selfQ, sp));
        }
        return near;
    }

    private void checkAura(Player p, double t) {
        Cfg c = cfg;
        List<Rot> rs = p.rots;
        int n = rs.size();
        if (n < 2) return;
        Rot a = rs.get(n - 2), b = rs.get(n - 1);
        if (b.t - a.t > (inferGround ? c.auraGapMsReplay : c.auraGapMs) || adiff(a.yaw, b.yaw) < c.auraTurn) return;
        boolean swung = false;
        for (double s : p.swings) if (Math.abs(s - b.t) <= 300) { swung = true; break; }
        if (!swung) return;
        if (stalled(a.t - 1000, b.t)) return;
        for (Stall g : choppy) if (g.to >= a.t - 1500 && g.from <= b.t) return;
        // Flicking back and forth faster than a hand can, with players in reach all round them.
        List<Flick> F = new ArrayList<>();
        double flickMs = inferGround ? c.auraFlickMsReplay : c.auraFlickMs;
        if (p.auraFlicks != null) for (Flick e : p.auraFlicks) if (b.t - e.t <= flickMs) F.add(e);
        p.auraFlicks = F;
        double dir = Js.sign(wrap(b.yaw - a.yaw));
        // An enemy has to be close, and it's aura only between 2+ players.
        Pos ap0 = posAt(p, b.t);
        List<Near> close = new ArrayList<>();
        for (Near x : nearAt(p, b.t)) if (hypot(x.at.x - ap0.x, x.at.y - ap0.y, x.at.z - ap0.z) <= c.auraEnemyNear) close.add(x);
        // The flicks have to land on 2+ different players (a target counts up to 10 blocks away).
        Player onto = flickTarget(p, b.yaw, b.t);
        if (onto == null) onto = flickTarget(p, a.yaw, a.t);
        if (adiff(a.yaw, b.yaw) >= c.auraFlickDeg && close.size() >= 2 && anyEnemy(p, close) && onto != null) {
            F.add(new Flick(b.t, dir, Js.round(adiff(a.yaw, b.yaw)), onto));
            int rev = 0;
            for (int i = 1; i < F.size(); i++) if (F.get(i).dir != F.get(i - 1).dir) rev++;
            Set<Player> targets = new HashSet<>();
            for (Flick e : F) targets.add(e.onto);
            if (F.size() >= c.auraFlicks && rev >= c.auraFlicks - 2 && targets.size() >= 2 && !(p.auraAt != 0 && b.t - p.auraAt < 3000) && !displacedLately(p, b.t)) {
                p.auraAt = b.t;
                StringBuilder turns = new StringBuilder();
                for (Flick e : F) { if (turns.length() > 0) turns.append(", "); turns.append(num(e.deg)).append('°'); }
                add(p, "KillAura", 2, "head flicked " + F.size() + " times in " + fixed((b.t - F.get(0).t) / 1000, 2) + "s while hitting (turns of " + turns + "), back and forth faster than a hand can", t, c.auraVL);
                return;
            }
        }
        Pos ap = posAt(p, b.t);
        Player ta = auraTarget(p, a.yaw, a.t, posAt(p, a.t)), tb = auraTarget(p, b.yaw, b.t, ap);
        if (ta == null || tb == null || ta == tb || (sameTeam(p, ta) && sameTeam(p, tb))) return;
        List<AuraSwitch> L = new ArrayList<>();
        if (p.auraSw != null) for (AuraSwitch e : p.auraSw) if (b.t - e.t <= c.auraWindowMs) L.add(e);
        p.auraSw = L;
        L.add(new AuraSwitch(b.t, Js.round(adiff(a.yaw, b.yaw)), new String[] {nameOr(ta), nameOr(tb)}));
        if (L.size() < c.auraSwitches || (p.auraAt != 0 && b.t - p.auraAt < 3000) || displacedLately(p, b.t)) return;
        p.auraAt = b.t;
        Set<String> names = new LinkedHashSet<>();
        for (AuraSwitch e : L) names.addAll(Arrays.asList(e.names));
        List<String> three = new ArrayList<>(names).subList(0, Math.min(3, names.size()));
        StringBuilder turns = new StringBuilder();
        for (AuraSwitch e : L) { if (turns.length() > 0) turns.append(", "); turns.append(num(e.deg)).append('°'); }
        add(p, "KillAura", 2, "head snapped straight from one player to another " + L.size() + " times in " + fixed((b.t - L.get(0).t) / 1000, 1) + "s while hitting (" + String.join(" and ", three) + "; turns of " + turns + "), landing dead on each one", t, c.auraVL);
    }

    private boolean anyEnemy(Player p, List<Near> close) {
        for (Near x : close) if (!sameTeam(p, x.q)) return true;
        return false;
    }

    private static String nameOr(Player q) { return q.name != null && !q.name.isEmpty() ? q.name : "a player"; }

    // One block every tick, many in a row: by hand (even spam clicking) it's at most about 6 in a
    // row. Clutch / scaffold modules place every tick.
    private void checkFastPlace(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        Place prev = p.places.size() >= 2 ? p.places.get(p.places.size() - 2) : null;
        boolean near = prev != null && Math.abs(prev.x - pl.x) <= 2 && Math.abs(prev.y - pl.y) <= 2 && Math.abs(prev.z - pl.z) <= 2;
        if (prev != null && near && t - prev.t <= 75) p.tickRun = (p.tickRun != 0 ? p.tickRun : 1) + 1; else { p.tickRun = 1; p.tickRunFrom = t; }
        // Too many in a second, even if not every single tick.
        List<Place> sec = new ArrayList<>();
        for (Place b : p.places) if (t - b.t <= 1000) sec.add(b);
        if (sec.size() >= c.fastPlaceSecond && !(p.fastPlaceAt != 0 && t - p.fastPlaceAt < 3000) && !stalled(sec.get(0).t, t) && secOk(p, sec)) {
            p.fastPlaceAt = t;
            add(p, "Scaffold", 2, "placed " + sec.size() + " blocks in " + fixed((t - sec.get(0).t) / 1000, 1) + "s (by hand it's at most about 11 in 1.5 s)", t, c.keepYVL);
            return;
        }
        if (p.tickRun < c.fastPlaceRun || (p.fastPlaceAt != 0 && t - p.fastPlaceAt < 3000)) return;
        if (stalled(p.tickRunFrom, t)) return;
        List<Place> run = new ArrayList<>(last(p.places, p.tickRun));
        double ms = t - run.get(0).t;
        if (ms > p.tickRun * 60) return;
        p.fastPlaceAt = t;
        int inAir = 0;
        for (Place b : run) if (!posAt(p, b.t).g) inAir++;
        if (inAir >= run.size() / 2.0) {
            // In mid-air: only a clutch that caught them after a knock counts, and only a real fall.
            List<Place> under = new ArrayList<>();
            for (Place b : run) if (b.under) under.add(b);
            if (under.size() < run.size() / 2.0 || !knockedOff(p, t, 2500)) return;
            boolean falling = false;
            for (Place b : run) if (fallingAt(p, b.t, b.feetY)) { falling = true; break; }
            if (!falling) return;
            Pos pos = posAt(p, run.get(0).t - 100);
            if (!voidBelow(pos.x, pos.y, pos.z, 4, run.get(0).t - 600)) return;
            proposeClutch(p, t, 2, "placed " + run.size() + " blocks in a row while falling, one every tick (" + num(ms) + " ms) - by hand it's at most about 6", under);
            return;
        }
        // Scaffold places under their feet. A burst against a wall or over their head is fast
        // clicking at most, which Hypixel allows.
        int under = 0;
        for (Place b : run) if (b.under) under++;
        if (under < run.size() / 2.0) return;
        add(p, "Scaffold", 2, "placed " + run.size() + " blocks in a row, one every tick (" + num(ms) + " ms) - by hand it's at most about 6", t, c.keepYVL);
    }

    /** Mid-air bursts and blocks not under their feet are fast clicking at most. */
    private boolean secOk(Player p, List<Place> sec) {
        int air = 0, under = 0;
        for (Place b : sec) { if (!posAt(p, b.t).g) air++; if (b.under) under++; }
        return air < sec.size() / 2.0 && under >= sec.size() / 2.0;
    }

    private boolean eggNear(Pending b) {
        for (Obj o : objects.values()) {
            if (o.type != 62) continue;   // thrown egg (bridge egg)
            for (double[] q : o.path) if (Math.abs(q[0] - b.x - 0.5) < 2.5 && Math.abs(q[1] - b.y) < 3.5 && Math.abs(q[2] - b.z - 0.5) < 2.5) return true;
        }
        // Along the line an egg was thrown (from where it appeared, along its velocity).
        for (Egg e : eggs) {
            if (b.t - e.t > 4000 || b.t < e.t - 100) continue;
            double px = b.x + 0.5 - e.x, py = b.y + 0.5 - e.y, pz = b.z + 0.5 - e.z;
            if (e.v == null || hypot(e.v[0], e.v[2]) < 1e-6) { if (hypot(px, pz) < 3 && Math.abs(py) < 4) return true; continue; }
            double len = hypot(e.v[0], e.v[2]), ux = e.v[0] / len, uz = e.v[2] / len;
            double along = px * ux + pz * uz, sideways = Math.abs(px * uz - pz * ux);
            if (along > -3 && along < 45 && sideways < 2.5 && Math.abs(py) < 4) return true;
        }
        return false;
    }

    private void breakAnim(Ev d, double t) {
        Player p = players.get(d.id);
        if (p == null) return;
        if (p.invis && !"dead".equals(p.invisKind) && d.stage >= 0) p.invisKind = "potion";   // digging: alive
        int x = (int) d.x, y = (int) d.y, z = (int) d.z;
        long k = bkey(x, y, z);
        if (d.stage >= 0) {
            if (p.dig == null || p.dig.k != k || p.dig.ended != 0) {
                // A new block: how long after the last break did it start?
                Brk last = p.breaks.isEmpty() ? null : p.breaks.get(p.breaks.size() - 1);
                Dig g = new Dig();
                g.k = k; g.x = x; g.y = y; g.z = z; g.t0 = t; g.from = t; g.max = d.stage; g.last = d.stage; g.n = 1;
                g.hist = new ArrayList<>(); g.hist.add(new double[] {t, d.stage});
                g.block = world.get(x, y, z); g.afterBreak = last != null ? t - last.t : 1e9; g.lastBreak = last;
                p.dig = g;
                checkAutoTool(p, t);
                checkToolNext(p, g, t);
                // No break delay is judged when the next block STARTS, not when it breaks.
                if (last != null && p.gapFor != last) {
                    p.gapFor = last;
                    Brk b = new Brk();
                    b.t = t; b.t0 = t; b.x = x; b.y = y; b.z = z; b.afterBreak = g.afterBreak; b.lastBreak = last;
                    checkBreakDelay(p, b);
                }
            } else if (d.stage < p.dig.last) {
                // The cracks went back without a stop: the server started its count over.
                Dig g = p.dig;
                g.from = t; g.max = d.stage; g.last = d.stage; g.n = 1;
                g.hist = new ArrayList<>(); g.hist.add(new double[] {t, d.stage});
            } else {
                Dig g = p.dig;
                g.max = Math.max(g.max, d.stage); g.last = d.stage; g.n++;
                if (g.hist.size() < 40) g.hist.add(new double[] {t, d.stage});
            }
        } else if (p.dig != null && p.dig.k == k && p.dig.ended == 0) {
            p.dig.ended = t;
            autoToolEnd(p, p.dig, t);
            // Broken (the block goes in the same tick) or stopped: blockGone decides.
            if (p.dig.goneAt != 0 && Math.abs(p.dig.goneAt - t) < 200) digDone(p, p.dig, t);
        }
    }

    private void blockGone(int x, int y, int z, int before, double t) {
        long k = bkey(x, y, z);
        for (Player p : players.values()) {
            Dig g = p.dig;
            if (g == null || g.k != k || g.done) continue;
            g.goneAt = t; g.block = before;
            if (g.ended != 0 && Math.abs(g.ended - t) < 200) digDone(p, g, t);
        }
    }

    private void digDone(Player p, Dig g, double t) {
        g.done = true;
        Brk brk = new Brk();
        brk.t = t; brk.t0 = g.t0; brk.from = g.from; brk.stage = g.max; brk.hist = g.hist; brk.x = g.x; brk.y = g.y; brk.z = g.z;
        brk.n = g.n; brk.block = g.block; brk.afterBreak = g.afterBreak; brk.lastBreak = g.lastBreak;
        p.breaks.add(brk);
        if (p.breaks.size() > 30) p.breaks.remove(0);
        checkFastMine(p, brk);
    }

    // ---------- checks ----------

    // Eagle: crouching for a tick or two at each block while bridging.
    private void crouch(Player p, double t, double ms) {
        if (p.dsCr == null) p.dsCr = new ArrayList<>();
        p.dsCr.add(new Crouch(t, ms, null));
        if (p.dsCr.size() > 80) p.dsCr.remove(0);
        p.crouches.add(new Crouch(t, ms, p.sneakEdge));
        p.sneakEdge = null;
        if (p.crouches.size() > 40) p.crouches.remove(0);
        checkEagle(p, t);
    }

    private void checkEagle(Player p, double t) {
        Cfg c = cfg;
        double from = t - c.eagleWindow;
        int bridge = 0;
        for (Place b : p.places) if (b.t >= from && b.under && !b.air && b.pitch >= c.eagleMinPitch) bridge++;
        if (bridge < 3) return;
        List<Crouch> cr = new ArrayList<>();
        for (Crouch x : p.crouches) if (x.t >= from) cr.add(x);
        if (cr.size() < c.eagleMinCrouches) return;
        if (p.eagleAt != 0 && t - p.eagleAt < 1000) return;   // one look per second
        if (handBridge(p, t)) return;
        // The module crouches the moment their next step would leave the block, every time.
        // People tap a bit early or late: a wide spread is a hand.
        List<Double> edgeL = new ArrayList<>();
        for (Crouch x : p.crouches) if (x.t >= t - c.eagleEdgeWindow && x.edge != null) edgeL.add(x.edge);
        edgeL = last(edgeL, c.eagleEdgeN);
        double[] edges = new double[edgeL.size()];
        for (int i = 0; i < edges.length; i++) edges[i] = edgeL.get(i);
        Arrays.sort(edges);
        Double spread = edges.length >= c.eagleMinCrouches ? edges[(int) Math.floor(edges.length * 0.75)] - edges[(int) Math.floor(edges.length * 0.25)] : null;
        // Not while watching a Hypixel /replay: its position updates are too coarse.
        if (spread != null && !inferGround) {
            // (Or already over the edge when they crouched: late, like a hand.)
            int zero = 0;
            for (double x : edges) if (x == 0) zero++;
            double late = (double) zero / edges.length;
            if (spread > c.eagleEdgeSpread || late >= c.eagleLateShare) return;
        }
        // Holding a good share of their crouches for 3+ ticks: a quick hand that sometimes taps short.
        List<Crouch> recentL = new ArrayList<>();
        for (Crouch x : p.crouches) if (x.t >= t - c.eagleEdgeWindow && x.ms <= 400) recentL.add(x);
        List<Crouch> recent = last(recentL, c.eagleEdgeN);
        if (recent.size() >= 8) {
            int held = 0;
            for (Crouch x : recent) if (x.ms > c.eagleShortMs) held++;
            if ((double) held / recent.size() >= c.eagleHeldShare) return;
        }
        // Too few crouches we could time against the edge to tell a hand from the module: wait.
        if (spread == null && c.eagleNeedEdges) return;
        int one = 0;
        for (Crouch x : cr) if (x.ms <= c.eagleOneTickMs) one++;
        double[][] tiers = {{c.eagleShortMs, 2, 1}, {c.eagleSlowMs, 3, c.eagleSlowAmount}};
        for (double[] tier : tiers) {
            double ms = tier[0], amt = tier[2];
            int ticks = (int) tier[1];
            // 3-tick crouches are quick hands too: only with the module's even timing.
            if (ticks == 3 && (spread == null || spread > c.eagleSlowSpread)) continue;
            int sh = 0;
            for (Crouch x : cr) if (x.ms <= ms) sh++;
            double share = (double) sh / cr.size();
            if (share < c.eagleShortShare || sh < c.eagleMinCrouches) continue;
            p.eagleAt = t;
            // Blatant: 4+ crouches in the window, all but at most one exactly one tick.
            boolean blatant = cr.size() >= c.eagleBlatantN && one >= cr.size() - c.eagleBlatantMiss;
            double amount = blatant ? c.eagleVL : amt == 1 && share >= 0.99 ? 1.5 : amt;
            addEagle(p, amount, "crouched " + cr.size() + " times in " + num(Js.round(c.eagleWindow / 1000 * 10) / 10) + "s while bridging, " + sh + " of them for 1-" + ticks + " ticks" + (one != 0 ? " (" + one + " for exactly one tick)" : ""), t, c.eagleVL);
            return;
        }
    }

    // Eagle that skips shifts: bridging with only a few crouches, every one of them a 1-2 tick
    // tap. By hand people either shift at every block or don't crouch at all.
    private void checkSkippedShifts(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        if (!pl.under || pl.air || pl.pitch < c.eagleMinPitch) return;
        // This bridge: blocks under their feet while standing, no long pauses.
        List<Place> g = new ArrayList<>();
        for (Place b : p.places) if (b.under && !b.air && b.pitch >= c.eagleMinPitch) g.add(b);
        int i = g.size() - 1;
        while (i > 0 && g.get(i).t - g.get(i - 1).t <= c.skipGapMs) i--;
        // The first 2 blocks are often placed from solid ground without a crouch: judge from the
        // third. A long crouch along the way restarts the stretch we judge.
        int from = i + 2;
        Crouch longC = null;
        double gi = g.get(i).t;
        for (Crouch x : p.crouches) if (x.ms > c.skipShortMs && x.t >= gi - 300 && x.t <= t) longC = x;
        boolean restarted = false;
        if (longC != null) {
            int j = i;
            while (j < g.size() && g.get(j).t <= longC.t) j++;
            if (j > from) { from = j; restarted = true; }
        }
        List<Place> run = from < g.size() ? g.subList(from, g.size()) : new ArrayList<>();
        if (run.size() < c.skipMinBlocks) return;
        double t0 = run.get(0).t;
        // A diagonal bridge puts down 2 blocks per step (one crouch): count steps.
        int steps = 0;
        for (int j = 0; j < run.size(); j++) if (j == 0 || run.get(j).t - run.get(j - 1).t > c.skipStepMs) steps++;
        // Once a bridge outgrows the placement list (60 blocks) its first block drops off every
        // placement: keep the same bridge so it's still judged once every few blocks.
        boolean full = i == 0 && from == 2 && p.places.size() >= 60 && !Double.isNaN(p.skipKey) && t - p.skipKeyAt <= c.skipGapMs;
        double key = full ? p.skipKey : t0;
        if (p.skipKey != key) { p.skipKey = key; p.skipN = run.size(); } else p.skipN = full ? p.skipN + 1 : run.size();
        p.skipKeyAt = t;
        if (p.skipFrom == key && p.skipN < p.skipNext) return;   // judged again every few more blocks
        if (p.sneak && t - p.sneakStart > c.skipShortMs) return;   // holding a crouch right now
        List<Crouch> cr = new ArrayList<>();
        for (Crouch x : p.crouches) if (x.t - x.ms >= t0 - 300 && x.t - x.ms <= t) cr.add(x);
        int now = p.sneak ? 1 : 0;   // a tap going on right now counts too
        if (cr.size() < c.skipMinCrouches || cr.size() + now > steps * c.skipMaxShare || steps - cr.size() - now < c.skipMinSkipped) return;
        // Diagonal bridge with a tap only every few steps: a hand's breezily-style diagonal.
        double ddx = Math.abs(run.get(run.size() - 1).x - run.get(0).x), ddz = Math.abs(run.get(run.size() - 1).z - run.get(0).z);
        if (Math.max(ddx, ddz) >= 3 && Math.min(ddx, ddz) >= 0.4 * Math.max(ddx, ddz) && (double) (cr.size() + now) / steps < c.skipDiagShare) return;
        for (Crouch x : cr) if (x.ms > c.skipShortMs) return;
        // Lag squeezes long crouches short. (Not our own teleport.)
        for (Stall s : stalls) if (!s.tp && s.to >= t0 - 800 && s.from <= t) return;
        int one = 0;
        for (Crouch x : cr) if (x.ms <= c.eagleOneTickMs) one++;
        // After a long crouch, only the module's 1-tick taps count.
        if (restarted && one < cr.size() * 0.5) return;
        p.skipFrom = key; p.skipNext = p.skipN + c.skipMinBlocks; p.skipAddAt = t;
        addEagle(p, cr.size() >= c.eagleBlatantN && one >= cr.size() - c.eagleBlatantMiss ? c.eagleVL : c.skipAmount,
                "bridged " + steps + " steps (" + run.size() + " blocks) but crouched only " + cr.size() + " times, every one a tap of 1-2 ticks" + (one != 0 ? " (" + one + " for exactly one tick)" : "") + " - people shift at every block (holding it 150 ms+) or not at all", t, c.eagleVL);
    }

    // How a hand bridges: it starts the bridge with a proper crouch (150 ms+) and puts some
    // blocks down while still crouched. Eagle taps at the edge from the first block.
    private boolean handBridge(Player p, double t) {
        Cfg c = cfg;
        List<Place> g = new ArrayList<>();
        for (Place b : p.places) if (b.under && !b.air && b.t <= t) g.add(b);
        if (g.isEmpty()) return false;
        int i = g.size() - 1;
        while (i > 0 && g.get(i).t - g.get(i - 1).t <= c.handBridgeGapMs) i--;
        List<Place> run = g.subList(i, g.size());
        double t0 = run.get(0).t;
        Crouch first = null;
        for (Crouch x : p.crouches) if (x.t - x.ms >= t0 - c.handBridgeLeadMs) { first = x; break; }
        double firstMs = first != null ? first.ms : (p.sneak && p.sneakStart >= t0 - c.handBridgeLeadMs ? t - p.sneakStart : 0);
        int sneaked = 0;
        for (Place b : run) if (b.sneak) sneaked++;
        double crouched = (double) sneaked / run.size();
        // Skipped shifts on this bridge (the module's own sign): no excuse.
        if (p.skipAddAt != 0 && p.skipAddAt >= t0) return false;
        return firstMs >= c.handBridgeHoldMs && crouched >= c.handBridgeCrouchedShare && run.size() <= c.handBridgeMaxBlocks;
    }

    /** Ticks until their next steps would leave the block under them (while bridging on the ground), or null. */
    private Double edgeTicks(Player p, double t) {
        if (!p.onGround) return null;
        boolean bridging = false;
        for (Place b : p.places) if (b.t >= t - 2500 && b.under && !b.air) { bridging = true; break; }
        if (!bridging) return null;
        List<Pos> tr = p.track;
        Pos a = tr.isEmpty() ? null : tr.get(tr.size() - 1);
        if (a == null || t - a.t > 300) return null;
        Pos b0 = null;
        for (int i = tr.size() - 2; i >= 0; i--) if (a.t - tr.get(i).t >= 90) { b0 = tr.get(i); break; }
        if (b0 == null || a.t - b0.t > 400 || a.tp) return null;
        double ticks = (a.t - b0.t) / 50, vx = (a.x - b0.x) / ticks, vz = (a.z - b0.z) / ticks, sp = hypot(vx, vz);
        if (sp < 0.02) return null;
        double ux = vx / sp, uz = vz / sp;
        int y = fl(p.y - 0.01);
        for (double s = 0; s <= 1; s += 0.01) if (!sup(p.x + ux * s, p.z + uz * s, y)) return s / sp;
        return null;
    }

    private boolean sup(double x, double z, int y) {
        World w = world;
        return w.solidAt(fl(x - 0.3), y, fl(z - 0.3)) || w.solidAt(fl(x - 0.3), y, fl(z + 0.3)) || w.solidAt(fl(x + 0.3), y, fl(z - 0.3)) || w.solidAt(fl(x + 0.3), y, fl(z + 0.3));
    }

    // Fell off the end of their bridge into the void: eagle crouches at the edge, so this counts
    // against Eagle. Not when knocked, out of blocks or lagging.
    private void checkBridgeFall(Player p, double t) {
        Place lastP = p.places.isEmpty() ? null : p.places.get(p.places.size() - 1);
        if (lastP == null || !lastP.under || lastP.air || t - lastP.t > 2500 || p.fellFrom == lastP.t || t - (p.bridgeFallAt != 0 ? p.bridgeFallAt : -1e9) < 3000) return;
        if (p.y > lastP.feetY - 2.5) return;
        int bridge = 0;
        for (Place b : p.places) if (b.under && !b.air && lastP.t - b.t <= 4000) bridge++;
        if (bridge < 3) return;
        p.fellFrom = lastP.t;
        if (hidden(p) || recentlyPushed(p, t, 2000) || stalled(lastP.t - 500, t) || laggy(p, lastP.t - 500, t)) return;
        if (!voidBelow(p.x, p.y, p.z, 40, lastP.t + 1)) return;   // dropping down onto something on purpose
        boolean ranOut = !isBlockItem(p.held);
        if (!ranOut && p.heldHistory != null) for (Held h : p.heldHistory) if (isBlockItem(h.prev) && !isBlockItem(h.id) && h.t >= lastP.t - 300 && h.t <= t) { ranOut = true; break; }
        if (ranOut) return;
        p.bridgeFallAt = t;
        if (p.eaglePend != null && !p.eaglePend.isEmpty()) p.eaglePend = new ArrayList<>();
        cool(p, "Eagle", cfg.eagleFallCool);
    }

    // Scaffold: keep-y, backwards faster than walking, impossible rotations.
    private void checkScaffold(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        List<Place> recent = new ArrayList<>();
        for (Place b : p.places) if (b.under && t - b.t < 3000) recent.add(b);
        // Keep-Y: a run of blocks at one height, placed while jumping fast. Blocks put onto an
        // existing bridge or floor don't count.
        List<Place> run = new ArrayList<>();
        for (int i = recent.size() - 1; i >= 0; i--) { if (recent.get(i).y != pl.y) break; run.add(0, recent.get(i)); }
        int fresh = 0;
        for (Place b : run) if (!b.onto) fresh++;
        if (!pl.onto && fresh >= c.keepYMinBlocks && !(p.keepYAt != 0 && t - p.keepYAt < c.keepYGapMs)) {
            Place r0 = run.get(0), r1 = run.get(run.size() - 1);
            double span = (r1.t - r0.t) / 1000;
            double dist = hypot(r1.px - r0.px, r1.pz - r0.pz);
            double speed = span > 0.25 ? dist / span : 0;
            int mid = 0;
            for (Place b : run) if (b.air && b.feetY - (b.y + 1) >= 0.5) mid++;
            int jumpy = jumpsBetween(p, r0.t, t);
            if (speed >= c.keepYMinSpeed * speedMul(p, t) && (double) mid / run.size() >= c.keepYMidAirShare && jumpy >= 2) {
                p.keepYAt = t;
                add(p, "Scaffold", 1, "jumped and placed " + mid + "/" + run.size() + " blocks mid-air without gaining height (" + fixed(speed, 1) + " b/s)", t, c.keepYVL);
            }
        }
        // Backwards faster than you can walk backwards (4.3 b/s), placing under themselves.
        List<Place> back = new ArrayList<>();
        for (Place b : recent) if (t - b.t < 1500) back.add(b);
        if (back.size() >= c.backMinBlocks && !(p.backAt != 0 && t - p.backAt < 1500)) {
            Place a = back.get(0), z = back.get(back.size() - 1);
            double span = (z.t - a.t) / 1000;
            double dx = z.px - a.px, dz = z.pz - a.pz;
            double speed = span > 0.3 ? hypot(dx, dz) / span : 0;
            int inAir = 0;
            for (Place b : back) if (b.air) inAir++;
            // (Not across a stall or their lag, or mostly mid-air: bunched blocks read as 11 b/s.)
            if (speed >= c.backMinSpeed * speedMul(p, t) && !recentlyPushed(p, t, 1500) && !stalled(a.t, t) && !laggy(p, a.t, t) && inAir <= back.size() / 2.0) {
                double moveYaw = yawTo(dx, dz);
                int facingBack = 0;
                for (Place b : back) if (adiff(b.yaw, moveYaw) > 120) facingBack++;
                if (facingBack >= back.size() * 0.8) {
                    p.backAt = t;
                    add(p, "Scaffold", 1, "bridged backwards at " + fixed(speed, 1) + " b/s placing " + back.size() + " blocks under themselves (walking backwards is 4.3 b/s)", t, c.backVL);
                }
            }
        }
        // Rotation: could their head (as the server saw it) have aimed at a face to place on?
        // Crouch-tapping at the edge leaves the head still while the body pivots: those blocks
        // are for the Eagle check, not this one.
        boolean tapping = p.sneak && t - p.sneakStart < 500;
        if (!tapping) for (Crouch x : p.crouches) if (t - x.t <= c.rotCrouchMs && x.ms < 500) { tapping = true; break; }
        Boolean ok = tapping ? Boolean.TRUE : couldAim(p, pl);
        if (Boolean.FALSE.equals(ok)) p.rotFails++; else if (Boolean.TRUE.equals(ok)) p.rotFails = 0;
        if (p.rotFails >= c.rotFailRun && !(p.rotAt != 0 && t - p.rotAt < 2000)) {
            p.rotAt = t;
            add(p, "Scaffold", 1, "placed " + p.rotFails + " blocks in a row under themselves while looking where they couldn't have aimed at any block face", t, c.rotVL);
            p.rotFails = 0;
        }
        checkRavenPitch(p, pl);
    }

    private static int byteAngle(double d) { return (int) Js.round(d * 256 / 360); }

    // Raven Scaffold: every head update during a run of blocks under their feet at pitch 85
    // exactly, while the yaw keeps turning.
    private void checkRavenPitch(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        Raven R = p.raven;
        List<Rot> rots = new ArrayList<>();
        if (R != null) for (Rot r : p.rots) if (r.t > R.last && r.t <= t) rots.add(r);
        boolean fixedPitch = byteAngle(pl.pitch) == c.ravenPitchByte;
        if (fixedPitch) for (Rot r : rots) if (byteAngle(r.pitch) != c.ravenPitchByte) { fixedPitch = false; break; }
        if (!fixedPitch) { p.raven = null; return; }
        if (R == null || t - R.last > 1000) { R = p.raven = new Raven(); R.last = t; }
        R.n++; R.last = t;
        for (Rot r : rots) R.yaws.add(byteAngle(r.yaw) & 255);
        R.yaws.add(byteAngle(pl.yaw) & 255);
        if (R.n >= c.ravenMinBlocks && R.yaws.size() >= c.ravenMinYaws && !(p.ravenAt != 0 && t - p.ravenAt < 5000)) {
            p.ravenAt = t;
            add(p, "Scaffold", 2, "Raven Scaffold: pitch stuck at exactly 85° for " + R.n + " blocks while turning " + R.yaws.size() + " yaw steps (hands: 6 at most)", t, c.ravenVL);
            p.raven = null;
        }
    }

    private int jumpsBetween(Player p, double a, double b) {
        int n = 0;
        boolean has = false, rising = false;
        double prevY = 0;
        for (Pos e : p.track) {
            if (e.t < a - 400 || e.t > b + 100) continue;
            if (has) {
                if (e.y - prevY > 0.05 && !rising) { rising = true; n++; }
                if (e.y - prevY < -0.02) rising = false;
            }
            prevY = e.y; has = true;
        }
        return n;
    }

    // Fall damage: they came straight down 2+ blocks and were still in the air 250 ms ago, with
    // something under them to land on.
    private boolean fallHurt(Player p, double t) {
        List<Pos> tr = p.track;
        double top = p.y, prev = p.y, airAt = Double.NaN;
        for (int k = tr.size() - 1; k >= 0 && t - tr.get(k).t <= 1500; k--) {
            double y = tr.get(k).y;
            if (y < prev - 0.05) break;   // going up before this: the drop starts here
            if (Double.isNaN(airAt) && y > p.y + 0.3) airAt = tr.get(k).t;
            prev = y;
            if (y > top) top = y;
        }
        return top - p.y >= 2 && !Double.isNaN(airAt) && t - airAt <= 250 && supportBelow(p.x, p.y, p.z, 2.5);
    }

    /** Hit (not fall damage) or near an explosion: what sends people off the map. */
    private boolean knockedOff(Player p, double t, double ms) { return t - p.knockAt < ms || nearExplosion(p, t, ms + 500); }

    private boolean recentlyPushed(Player p, double t, double ms) { return t - p.hurtAt < ms || t - p.velAt < ms || nearExplosion(p, t, ms + 1500); }

    private static final double[] EYES = {1.62, 1.54}, NUDGE = {-1.4, 0, 1.4}, STEPS = {0.2, 0.4, 0.6, 0.8};

    /**
     * Could their head, as the server saw it around the placement, have been looking at the face
     * the block was placed against? A real raytrace. Null: we can't tell.
     */
    private Boolean couldAim(Player p, Place pl) {
        World w = world;
        boolean support = false;
        for (int[] f : FACES) {
            int s = w.get(pl.x + f[0], pl.y + f[1], pl.z + f[2]);
            if (s == -1) return null;
            if (s > 0 && solid(s)) support = true;
        }
        if (!support) return null;   // placed against something we don't know about
        List<Rot> rots = new ArrayList<>();
        for (Rot r : p.rots) if (r.t >= pl.t - 150 && r.t <= pl.t + 60) rots.add(r);
        rots.add(rotAt(p, pl.t - 150));
        List<Pos> poss = new ArrayList<>();
        poss.add(posAt(p, pl.t));
        poss.add(posAt(p, pl.t - 100));
        Pos nxt = null;
        for (Pos e : p.track) if (e.t > pl.t) { nxt = e; break; }
        if (nxt != null && nxt.t - pl.t < 150) {
            poss.add(nxt);
            // The spot they clicked from is usually between two updates.
            Pos a = poss.get(0);
            if (!nxt.tp) for (double u : STEPS) poss.add(new Pos(Double.NaN, a.x + (nxt.x - a.x) * u, a.y + (nxt.y - a.y) * u, a.z + (nxt.z - a.z) * u, false));
        }
        for (Pos pos : poss) for (double eye : EYES) {
            double ex = pos.x, ey = pos.y + eye, ez = pos.z;
            for (Rot r : rots) for (double dyaw : NUDGE) for (double dp : NUDGE) {
                double yaw = (r.yaw + dyaw) / Js.DEG, pitch = Math.max(-90, Math.min(90, r.pitch + dp)) / Js.DEG;
                double vx = -StrictMath.sin(yaw) * StrictMath.cos(pitch), vy = -StrictMath.sin(pitch), vz = StrictMath.cos(yaw) * StrictMath.cos(pitch);
                int[] hit = raycast(ex, ey, ez, vx, vy, vz, 5.0, pl);
                if (hit != null && hit[0] + hit[3] == pl.x && hit[1] + hit[4] == pl.y && hit[2] + hit[5] == pl.z) return true;
            }
        }
        return false;
    }

    /** First solid block along a ray (voxel walk): {x, y, z, nx, ny, nz}. The block judged and blocks placed after it count as air. */
    private int[] raycast(double ox, double oy, double oz, double vx, double vy, double vz, double maxD, Place skip) {
        int x = fl(ox), y = fl(oy), z = fl(oz);
        int sx = vx > 0 ? 1 : -1, sy = vy > 0 ? 1 : -1, sz = vz > 0 ? 1 : -1;
        double tdx = Math.abs(1 / (vx != 0 ? vx : 1e-12)), tdy = Math.abs(1 / (vy != 0 ? vy : 1e-12)), tdz = Math.abs(1 / (vz != 0 ? vz : 1e-12));
        double tx = (vx > 0 ? x + 1 - ox : ox - x) * tdx, ty = (vy > 0 ? y + 1 - oy : oy - y) * tdy, tz = (vz > 0 ? z + 1 - oz : oz - z) * tdz;
        int nx = 0, ny = 0, nz = 0;
        double d = 0;
        for (int i = 0; i < 20 && d <= maxD; i++) {
            if (tx < ty && tx < tz) { x += sx; d = tx; tx += tdx; nx = -sx; ny = 0; nz = 0; }
            else if (ty < tz) { y += sy; d = ty; ty += tdy; nx = 0; ny = -sy; nz = 0; }
            else { z += sz; d = tz; tz += tdz; nx = 0; ny = 0; nz = -sz; }
            if (d > maxD) break;
            if (x == skip.x && y == skip.y && z == skip.z) continue;
            int s = world.get(x, y, z);
            if (s > 0 && solid(s)) {
                Double at = placedAt.get(bkey(x, y, z));
                if (!(at != null && at > skip.t)) return new int[] {x, y, z, nx, ny, nz};
            }
        }
        return null;
    }

    private static String blockName(int state) {
        if (state <= 0) return "a block";
        switch (state >> 4) {
            case 35: return "wool";
            case 121: return "end stone";
            case 5: return "wood";
            case 159: case 172: return "clay";
            case 49: return "obsidian";
            case 20: case 95: return "glass";
            case 26: return "a bed";
            case 65: return "a ladder";
            case 24: return "sandstone";
            default: return "a block";
        }
    }

    // FastMine: the server sends how far the break got (stage 0-9). A legit break needs 100%; the
    // server lets a break through from 70% on, which is what fast mine uses.
    private void checkFastMine(Player p, Brk brk) {
        Cfg c = cfg;
        double t = brk.t;
        if (brk.n < 2) return;   // instant or too few updates to judge
        if (brk.stage >= 10) { cool(p, "FastMine", 1); return; }
        // How far along was it when it broke? The cracks grow at a steady rate.
        List<double[]> h = new ArrayList<>();
        for (double[] e : brk.hist) if (e[1] >= 0 && e[1] <= 9) h.add(e);
        if (h.size() >= 3 && brk.stage >= 6) {
            double[] a = h.get(0), z = h.get(h.size() - 1);
            double span = z[0] - a[0];
            if (span >= 90 && z[1] > a[1]) {
                double rate = (z[1] - a[1]) / span;   // stages per ms
                double est = Math.min(10, z[1] + 0.5 + rate * (t - z[0])) * 10;   // percent done
                if (est >= c.fastMineDonePct) { cool(p, "FastMine", 1); return; }
                if (stalled(brk.from, brk.t)) return;
                if (p.fastMine == null) p.fastMine = new ArrayList<>();
                p.fastMine.add(brk.stage);
                double amount = est < 85 ? c.fastMineVL : 2;
                add(p, "FastMine", amount, "broke " + blockName(brk.block) + " when it was only about " + num(Js.round(est / 5) * 5) + "% done (the cracks were growing steadily and stopped at stage " + num(z[1]) + " of 10; a normal break needs 100%)", t, c.fastMineVL);
                return;
            }
        }
        if (brk.stage < 7) return;   // the server wouldn't allow it: not a normal break
        // Our own lag can hold back the last stage updates.
        if (stalled(brk.from, brk.t)) return;
        double amount = 10 - brk.stage;   // stage 9: 1, 8: 2, 7: 3
        String name = blockName(brk.block);
        int pct = brk.stage * 10;
        if (p.fastMine == null) p.fastMine = new ArrayList<>();
        p.fastMine.add(brk.stage);
        add(p, "FastMine", amount, "broke " + name + " when it was only " + pct + "-" + (pct + 9) + "% done (" + p.fastMine.size() + " fast break" + (p.fastMine.size() > 1 ? "s" : "") + " this game; a normal break needs 100%)", t, c.fastMineVL);
    }

    // BreakDelay: vanilla waits 6 ticks after a break before the next block starts.
    private void checkBreakDelay(Player p, Brk brk) {
        Cfg c = cfg;
        double g = brk.afterBreak;
        Brk lastB = brk.lastBreak;
        if (lastB == null || g > 1500) return;
        boolean near = Math.abs(lastB.x - brk.x) + Math.abs(lastB.y - brk.y) + Math.abs(lastB.z - brk.z) <= 3;
        if (!near) return;
        // Our lag bunches the break and the next start together.
        if (g <= c.breakDelayShortMs && stalled(lastB.t - 300, brk.t0 + 100)) return;
        if (p.gaps == null) p.gaps = new ArrayList<>();
        p.gaps.add(g);
        if (p.gaps.size() > 8) p.gaps.remove(0);
        if (p.gapT == null) p.gapT = new ArrayList<>();
        p.gapT.add(brk.t);
        if (p.gapT.size() > 8) p.gapT.remove(0);
        // Three blocks in a row each started within ~2 ticks of the last breaking.
        List<Double> q2 = last(p.gaps, 2), qt = last(p.gapT, 2);
        if (q2.size() == 2 && q2.get(0) <= c.breakDelayQuickMs && q2.get(1) <= c.breakDelayQuickMs && qt.get(1) - qt.get(0) <= 3000) {
            add(p, "BreakDelay", c.breakDelayVL, "started the next block " + num(q2.get(0)) + " ms and " + num(q2.get(1)) + " ms after each break, twice in a row (the game waits 300 ms)", brk.t, c.breakDelayVL);
            p.gaps = new ArrayList<>(); p.gapT = new ArrayList<>();
            return;
        }
        List<Double> lastN = last(p.gaps, Math.max(c.breakDelayMinRun, 5));
        int sh = 0;
        double sum = 0;
        for (double x : lastN) if (x <= c.breakDelayShortMs) { sh++; sum += x; }
        if (lastN.size() >= c.breakDelayMinRun && sh >= c.breakDelayMinRun && (double) sh / lastN.size() >= 0.75) {
            double avg = Js.round(sum / sh);
            add(p, "BreakDelay", sh == lastN.size() ? 1.5 : 1, "started the next block " + num(avg) + " ms after each break, " + sh + " of the last " + lastN.size() + " times (the game waits 300 ms)", brk.t, c.breakDelayVL);
            p.gaps = new ArrayList<>();
        }
    }

    // Jump reset: a hit on someone standing on the ground lifts them ~0.92 blocks. If they jump on
    // the same tick the knockback lands, the jump replaces it: top ~1.3 up.
    private void startJumpReset(Player p, double t, boolean fall) {
        if (p.jr != null) { p.jr = null; return; }   // hit again before the top: the first one's height is spoiled
        List<Pos> tr = p.track;
        Pos lastP = tr.isEmpty() ? null : tr.get(tr.size() - 1);
        if (fall || lastP == null || !lastP.g || lastP.tp) return;
        for (int k = tr.size() - 1; k >= 0 && t - tr.get(k).t <= cfg.jumpResetStandMs; k--) if (!tr.get(k).g || Math.abs(tr.get(k).y - lastP.y) > 0.01) return;
        if (nearExplosion(p, t, 1500) || climbOrSlow(p.x, p.y, p.z) || webNear(p.x, p.y, p.z)) return;
        Jr j = new Jr();
        j.t = t; j.y0 = lastP.y; j.peak = lastP.y;
        p.jr = j;
    }

    private void trackJumpReset(Player p, double t, boolean abs, double oy) {
        Jr j = p.jr;
        if (abs || t - j.t > 1500) { p.jr = null; return; }
        if (p.y > oy + 1e-6) j.rose = true;
        if (p.y > j.peak) j.peak = p.y;
        // Past the top (0.1 below it) or landed.
        if (!j.rose || t - j.t < 150 || (!p.onGround && p.y >= j.peak - 0.1)) return;
        p.jr = null;
        if (stalled(j.t, t)) return;
        // Their own lag in the air (updates missing, then bunched) spoils the height.
        List<Pos> air = new ArrayList<>();
        for (Pos e : p.track) if (e.t > j.t && e.t <= t) air.add(e);
        int bunched = 0;
        for (int i = 0; i < air.size(); i++) { if (i > 0 && air.get(i).gap > 250) return; if (air.get(i).gap < 20) bunched++; }
        if (bunched >= 2) return;
        double h = j.peak - j.y0;
        String kind = h >= 0.8 && h <= 1.1 ? "miss" : h >= 1.15 && h <= 1.36 ? "reset" : null;
        if (kind == null) return;
        // The first rise tells the two apart too: knockback alone lifts them 11/32 on the first
        // tick, a jump on that tick 13/32.
        Pos up = null;
        for (Pos e : air) if (e.y > j.y0 + 0.01) { up = e; break; }
        if (up == null) return;
        for (Pos e : air) if (e.t < up.t && e.y < j.y0 - 0.01) return;
        if (kind.equals("reset") && up.y - j.y0 < 0.38) return;
        p.jrN++;
        if (kind.equals("reset")) p.jrR++;
        Cfg c = cfg;
        int n = p.jrN, r = p.jrR;
        if (!kind.equals("reset") || n < c.jumpResetMinHits || (double) r / n < c.jumpResetShare) return;
        // The first time it's a flag; each reset after that while the share stays up adds 1.
        add(p, "JumpReset", p.jrFlagged ? 1 : c.jumpResetVL, "jumped on the exact tick the knockback landed on " + r + " of the " + n + " hits they took on the ground this game (" + num(Js.round((double) r / n * 100)) + "%) - by hand nobody kept 80% over 8+ hits in 100+ saved games", t, c.jumpResetVL);
        p.jrFlagged = true;
    }

    // Stasis: hanging still mid-air with nothing below, while still doing things: turning their
    // head, placing blocks, swinging, throwing a pearl.
    private static boolean standHeight(double y) {
        double fy = y - Math.floor(y);
        for (double h : STAND_HEIGHTS) if (Math.abs(fy - h) < 0.001) return true;
        return false;
    }

    private void stasisLife(Player p, double t, String kind) {
        if (t - p.lastMove < 200) { p.hang = null; return; }
        if (p.hang == null) {
            double x = p.x, y = p.y, z = p.z;
            if (p.onGround || hidden(p)) return;
            // Feet exactly at a standing height: standing on something we don't know about.
            if (standHeight(p.y)) return;
            if (supportBelow(x, y, z, 0.6) || climbOrSlow(x, y, z) || webNear(x, y, z, p.lastMove - 500)) return;
            Hang h = new Hang();
            h.from = p.lastMove; h.y = p.y; h.voidBelow = voidBelow(x, y, z, 5);
            p.hang = h;
        }
        p.hang.signs.add(t);
        p.hang.kinds.add(kind);
        if (p.hang.signs.size() > 200) p.hang.signs.remove(0);
        // Flag while they're still hanging there, as soon as it's clear.
        judgeHang(p, p.hang, t, false);
    }

    // Signs of life that came spread out while they hung there prove it isn't lag.
    private void judgeHang(Player p, Hang h, double t, boolean ended) {
        double ms = t - h.from;
        if (ms < cfg.stasisMinMs || hidden(p)) return;
        if (webNear(p.x, p.y, p.z, h.from - 500)) return;   // a web put there since (or one they were in, broken)
        double first = h.signs.get(0), lastS = h.signs.get(h.signs.size() - 1);
        boolean spread = (h.signs.size() >= 2 && lastS - first >= 150) || (ended && t - first >= 300);
        if (!spread) return;
        if (stalled(h.from, t)) return;   // our lag freezes everyone
        double amt = ms >= 1500 ? 2 : 1;
        if (h.amt >= amt) return;
        List<String> did = new ArrayList<>();
        if (h.kinds.contains("look")) did.add("turning their head");
        if (h.kinds.contains("block")) did.add("placing blocks");
        if (h.kinds.contains("pearl")) did.add("throwing a pearl");
        if (h.kinds.contains("swing")) did.add("swinging");
        String what = did.size() > 1 ? String.join(", ", did.subList(0, did.size() - 1)) + " and " + did.get(did.size() - 1) : did.isEmpty() ? "undefined" : did.get(0);
        double add = amt - h.amt;
        h.amt = amt;
        add(p, "Stasis", add, (ended ? "hung still in mid-air for" : "has hung still in mid-air for") + " " + fixed(ms / 1000, 1) + "s" + (ended ? "" : " so far") + " with " + (h.voidBelow ? "nothing" : "no block") + " below, while still " + what, t, cfg.stasisVL + (h.voidBelow ? 0 : 1));
    }

    // Stasis after a hit: knocked, then hanging still in mid-air for a second or more with no
    // block below, then carrying on from the same spot.
    private void checkHitHang(Player p, double t, boolean wasGround, double ox, double oy, double oz) {
        Cfg c = cfg;
        double from = p.lastMove, ms = t - from;
        if (ms < c.hitHangMs || wasGround || hidden(p) || (p.spawnAt != 0 && t - p.spawnAt < 3000)) return;
        if (from - Math.max(p.hurtAt, p.velAt) > c.hitHangHitMs) return;
        if (hypot(p.x - ox, p.z - oz) > 2 || Math.abs(p.y - oy) > 2) return;
        if (standHeight(oy)) return;
        if (supportBelow(ox, oy, oz, 0.6) || climbOrSlow(ox, oy, oz) || webNear(ox, oy, oz, from - 500)) return;
        if (voidBelow(ox, oy, oz, 6) || stalled(from, t)) return;
        // Something from them while they hung there, or 2 s+ like Timer.
        boolean life = p.hang != null && p.hang.from == from && !p.hang.signs.isEmpty();
        if (!life && ms < c.freezeQuietMs) return;
        p.hang = null; p.stasisAt = t;
        add(p, "Stasis", c.stasisVL + 1, "hung still in mid-air for " + fixed(ms / 1000, 1) + "s right after being hit, with no block below, then carried on from the same spot", t, c.stasisVL + 1);
    }

    private void checkStasisEnd(Player p, double t, double ox, double oy, double oz) {
        Hang h = p.hang;
        p.hang = null;
        if (h == null) return;
        judgeHang(p, h, t, true);
        // (The same hang isn't a Timer freeze too.)
        if (h.amt != 0) p.stasisAt = t;
    }

    // Timer (freeze): the game paused for a moment, so nothing at all comes from them and they
    // hang in the air; then they carry on from the same spot. Judged by gravity.
    private void trackFall(Player p, double t, boolean abs, double ox, double oy, double oz, double gap) {
        if (hidden(p) || (abs && (hypot(p.x - ox, p.z - oz) > 4.5 || p.y > oy + 0.5))) { p.fall = null; return; }
        // Going up: a new jump or a knock (the landing before it isn't always sent).
        if (p.y > oy + 1e-6) { p.fall = p.onGround ? null : new Fall(p.x, p.y, p.z, t); return; }
        Fall f = p.fall;
        if (f != null && checkFreeze(p, f, t, gap, ox, oy, oz)) { p.fall = null; return; }
        // Standing on a block (even if it's gone later, or the update says in the air).
        if (p.onGround || supportBelow(p.x, p.y, p.z, 0.05)) { p.fall = null; return; }
        if (f == null || p.y >= f.y) p.fall = new Fall(p.x, p.y, p.z, t);
    }

    private boolean checkFreeze(Player p, Fall f, double t, double gap, double ox, double oy, double oz) {
        Cfg c = cfg;
        double E = t - f.t;
        double n = Math.floor((E - c.freezeSlackMs) / TICK * c.freezeRate);
        if (n < c.freezeMinTicks) return false;
        double want = FALL[(int) Math.min(n, FALL.length - 1)];
        double fell = f.y - p.y;
        if (want - fell < c.freezeMargin) return false;
        // Not a freeze: walking along at the same height (standing on something we don't know).
        if (p.y >= oy - 1e-6 && hypot(p.x - ox, p.z - oz) > 0.01) return true;
        if (stalled(f.t, t)) return true;   // our lag
        if (p.spawnAt != 0 && t - p.spawnAt < 2000) return true;
        // Anything they could have stood on along the way. Blocks a teammate put there while
        // they were frozen don't count.
        double frozeAt = gap >= 300 ? t - gap : t;
        List<double[]> path = new ArrayList<>();
        for (Pos e : p.track) if (e.t >= f.t && e.t < t) path.add(new double[] {e.x, e.y, e.z});
        path.add(new double[] {ox, oy, oz});
        path.add(new double[] {p.x, p.y, p.z});
        for (double[] q : path) if (couldStand(q[0], q[1], q[2], frozeAt, f.t - 1000)) return true;
        // Water, a web or a ladder slows a fall (not one a teammate put there while they were frozen).
        if (climbOrSlow(f.x, f.y, f.z, frozeAt) || climbOrSlow(p.x, p.y, p.z, frozeAt)) return true;
        double frozen = gap >= 300 ? gap : 0;
        // Water anywhere along the way: falling through a waterfall slows you right down.
        boolean wet = false;
        List<double[]> way = new ArrayList<>();
        way.add(new double[] {f.x, f.y, f.z});
        way.addAll(path);
        for (int k = 1; k < way.size() && !wet; k++) {
            double[] A = way.get(k - 1), B = way.get(k);
            double ax = A[0], ay = A[1], az = A[2], bx = B[0], by = B[1], bz = B[2];
            int steps = (int) Math.min(40, Math.ceil(Math.max(Math.abs(by - ay), hypot(bx - ax, bz - az)) / 0.5));
            for (int s = 1; s <= steps && !wet; s++) {
                double u = (double) s / steps;
                wet = climbOrSlow(ax + (bx - ax) * u, ay + (by - ay) * u, az + (bz - az) * u, frozeAt);
            }
        }
        if (wet && frozen < c.freezeWetMs) return true;
        // A cobweb anywhere along the way (even one broken since): a web nearly stops you dead, and
        // you sink so slowly Hypixel sends a move only every ~1.5 s, so it looks just like a freeze.
        for (int k = 1; k < way.size(); k++) {
            double[] A = way.get(k - 1), B = way.get(k);
            double ax = A[0], ay = A[1], az = A[2], bx = B[0], by = B[1], bz = B[2];
            int steps = (int) Math.min(40, Math.ceil(Math.max(Math.abs(by - ay), hypot(bx - ax, bz - az)) / 0.5));
            for (int s = 0; s <= steps; s++) {
                double u = steps == 0 ? 0 : (double) s / steps;
                if (webNear(ax + (bx - ax) * u, ay + (by - ay) * u, az + (bz - az) * u, f.t - 500)) return true;
            }
        }
        if (p.stasisAt == t) return true;   // said as Stasis
        boolean voidB = voidBelow(f.x, f.y, f.z, 6);
        boolean knocked = f.t - Math.max(p.hurtAt, p.velAt) < 2500;
        // Not hit and not over the void: a short hang there is lag. Timer shows up after a knock
        // off the map, or as a long freeze.
        if (!knocked && !voidB && frozen < c.freezeQuietMs) {
            // A short quiet freeze only builds score: a second one flags.
            add(p, "Timer", 0.5, "froze in mid-air twice for a short moment with no movement (" + fixed(frozen / 1000, 1) + "s this time), not hit and not over the void", t, c.freezeVL);
            return true;
        }
        String extra = knocked && voidB ? ", right after being knocked off, over the void" : knocked ? ", right after being knocked" : voidB ? ", over the void" : "";
        String fellBy = wet ? "falling through water, and water never stops you dead" : "they fell only " + fixed(Math.max(0, fell), 1) + " blocks in " + fixed(E / 1000, 1) + "s, gravity pulls you down at least " + fixed(want, 0);
        String why = frozen != 0
                ? "froze " + (wet ? "in water" : "in mid-air") + " for " + fixed(frozen / 1000, 1) + "s with no movement or head turns at all" + extra + ", then carried on from the same spot (" + fellBy + ")"
                : "fell in slow motion" + extra + " (" + fellBy + "): their game was running slower than normal";
        add(p, "Timer", 1 + (voidB ? 0.5 : 0) + (knocked ? 0.5 : 0), why, t, c.freezeVL);
        return true;
    }

    // KB displacement: around each attack the server-side head turns away for one update and
    // snaps straight back; knockback follows the attacker's yaw. Judged per swing at a nearby
    // player, once the update after the turn is in.
    private void checkDisplaceSwings(Player p) {
        if (p.swingQ == null || p.swingQ.isEmpty()) return;
        List<Rot> rs = p.rots;
        int n = rs.size(), maxL = cfg.displaceMaxUpdates;
        List<Double> keep = new ArrayList<>();
        for (double st : p.swingQ) {
            // The update the swing went out with: the last one at/before it.
            int k = -1;
            for (int i = n - 1; i >= 0; i--) if (rs.get(i).t <= st + 30) { k = i; break; }
            if (k < 0 || rs.get(k).t < st - 160) continue;
            if (k + 1 >= n) { if (rs.get(n - 1).t - st < 600) keep.add(st); continue; }   // wait for the next update
            boolean found = false, waiting = false;
            // The turn: updates i..j-1 (it has the swing's update or the one before), back at j.
            outer:
            for (int i = Math.max(1, k - maxL + 1); i <= k; i++) {
                if (p.displaceSeen != 0 && rs.get(i).t <= p.displaceSeen) continue;
                for (int j = Math.max(i + 1, k); j <= i + maxL; j++) {
                    if (j >= n) { waiting = true; break; }
                    if (displaceSpike(p, rs.get(i - 1), new ArrayList<>(rs.subList(i, j)), rs.get(j), st)) { p.displaceSeen = rs.get(j - 1).t; found = true; break outer; }
                }
            }
            if (!found && waiting && rs.get(n - 1).t - st < 600) keep.add(st);
        }
        p.swingQ = keep;
    }

    // Snap hit: the head snaps 90° onto someone beside them for exactly one update, hits them,
    // then lands straight back where it was.
    private boolean snapHit(Player a, Rot b, List<Rot> run, Rot f, double t, double out, double back, int busy, List<Object[]> onto) {
        Cfg c = cfg;
        if (run.size() != 1 || onto.size() != 1 || busy != 0) return false;
        if (Math.min(out, back) < c.displaceOneAt || adiff(b.yaw, f.yaw) > c.snapBackDeg) return false;
        Player q = (Player) onto.get(0)[0];
        double d = (Double) onto.get(0)[1];
        if (d > 4.5 || sameTeam(a, q)) return false;
        Rot r = run.get(0);
        boolean hurt = false;
        if (q.hurts != null) for (Hurt h : q.hurts) if (!h.fall && h.t >= Math.min(r.t, t) - 50 && h.t <= Math.max(r.t, t) + c.snapHurtMs) { hurt = true; break; }
        if (!hurt) return false;
        a.displaceHits++;
        double deg = Js.round(Math.min(out, back));
        addDisplace(a, c.displaceVL, "snapped their head " + num(deg) + "° onto " + nameOr(q) + " for one update to hit them, then straight back (knockback goes where the head points); " + a.displaceHits + " hit" + (a.displaceHits > 1 ? "s" : "") + " like this", t);
        return true;
    }

    private boolean steadySince(Player p, double from, double to) {
        double prev = from;
        for (Pos e : p.track) {
            if (e.t <= from) continue;
            if (e.t >= to) break;
            if (e.tp || e.t - prev > 300) return false;
            prev = e.t;
        }
        return to - prev <= 300;
    }

    private boolean displaceSpike(Player a, Rot b, List<Rot> run, Rot f, double t) {
        Cfg c = cfg;
        Rot r = run.get(0), lastR = run.get(run.size() - 1);
        // A head that stays still comes as moves without a look, so the last look can be older:
        // fine while their moves kept coming.
        boolean steady = r.t - b.t > 300;
        if ((steady && !steadySince(a, b.t, r.t)) || f.t - lastR.t > 300 || lastR.t - r.t > 200) return false;
        // Our connection hiccuped in the last 2 s: head updates come late and bunched.
        if (stalled(b.t - 1700, f.t)) return false;
        for (Stall g : choppy) if (g.to >= b.t - 2000 && g.from <= f.t + 300) return false;
        double out = 180, back = 180;
        for (Rot x : run) { out = Math.min(out, adiff(x.yaw, b.yaw)); back = Math.min(back, adiff(x.yaw, f.yaw)); }
        if (out < c.displaceAt || back < c.displaceAt) return false;
        // After a still head: big turns that land exactly back only.
        if (steady && (Math.min(out, back) < c.displaceOneAt || adiff(b.yaw, f.yaw) > c.snapBackDeg)) return false;
        // Held away for 2-3 updates: only a turn right round.
        if (run.size() > 1 && Math.min(out, back) < c.displaceLongAt) return false;
        if (adiff(b.yaw, f.yaw) > c.displaceAround) return false;   // straight back to where it was
        // Flicking about in big turns just before: a kill aura switching between players.
        int busy;
        {
            List<Rot> rs = a.rots;
            int big = 0;
            for (int i = 1; i < rs.size(); i++) if (rs.get(i).t < b.t && rs.get(i).t >= b.t - c.displaceBusyMs && rs.get(i).t - rs.get(i - 1).t <= 160 && adiff(rs.get(i).yaw, rs.get(i - 1).yaw) >= 90) big++;
            busy = big;
            if (inferGround && big >= 2) {
                int around = 0;
                for (Near x : nearAt(a, b.t)) if (x.q != a && hypot(x.at.x - a.x, x.at.z - a.z) <= 6) around++;
                if (around >= 2) return false;
            }
        }
        // ...which was at a player in hitting range.
        Pos ap = posAt(a, r.t);
        Player v = null;
        double vd = 1e9;
        boolean other = false;
        List<Object[]> onto = new ArrayList<>();   // players the turn landed on
        // Everyone near them, you included (a cheater hitting you counts too).
        List<Near> near = new ArrayList<>();
        for (Player q : players.values()) if (q != a && !hidden(q)) near.add(new Near(q, posAt(q, r.t)));
        // You, where you were at that moment.
        if (self != null && Math.abs(r.t - self.t) < 1500) {
            Pos sp = self;
            for (Pos e : selfTrack) if (Math.abs(e.t - r.t) < Math.abs(sp.t - r.t)) sp = e;
            near.add(new Near(Player.you(), sp));
        }
        for (Near nq : near) {
            Player q = nq.q;
            Pos qp = nq.at;
            double d = hypot(qp.x - ap.x, qp.y - ap.y, qp.z - ap.z);
            // Closer than 1.2: inside each other, where aim goes everywhere.
            if (d < cfg.displaceMinDist) continue;
            double want = yawTo(qp.x - ap.x, qp.z - ap.z);
            // Snapped onto another player close by: switching targets, which is Kill Aura's.
            boolean replay = inferGround;
            boolean allOn = true;
            for (Rot x : run) if (!(adiff(x.yaw, want) <= (replay ? c.displaceOtherAim : c.auraAim))) { allOn = false; break; }
            if (d <= (replay ? 6 : 4.5) && allOn && adiff(b.yaw, want) > 45) { other = true; onto.add(new Object[] {q, d}); continue; }
            if (d > 4.5) continue;
            // Held away for longer with someone there: they may have hit that player.
            if (run.size() > 1) {
                boolean all40 = true;
                for (Rot x : run) if (!(adiff(x.yaw, want) <= 40)) { all40 = false; break; }
                if (all40) { other = true; continue; }
            }
            if (d >= vd) continue;
            if (sameTeam(a, q)) continue;
            boolean close45 = false;
            for (Rot x : run) if (adiff(x.yaw, want) < 45) { close45 = true; break; }
            if (adiff(b.yaw, want) > 70 || adiff(f.yaw, want) > 70 || close45) continue;
            v = q; vd = d;
        }
        if (other && snapHit(a, b, run, f, t, out, back, busy, onto)) return true;
        if (v == null || other) return false;
        double deg = Js.round(Math.min(out, back));
        String ups = run.size() == 1 ? "one update" : run.size() + " updates";
        a.displaceHits++;
        String what = deg >= 135
                ? "turned their head right round (" + num(deg) + "°) for " + ups + " exactly when hitting " + nameOr(v) + ", then straight back (knockback goes where the head points, so they flew back through them)"
                : "turned their head " + num(deg) + "° sideways for " + ups + " exactly when hitting " + nameOr(v) + ", then straight back (knockback goes where the head points)";
        // One big turn is enough.
        addDisplace(a, deg >= c.displaceOneAt ? c.displaceVL : 1, what + "; " + a.displaceHits + " hit" + (a.displaceHits > 1 ? "s" : "") + " like this", t);
        return true;
    }

    // AutoBlock: blocking dropped for exactly one tick at each hit.
    private void onSwing(Player p, double t) {
        if (p.swingQ == null) p.swingQ = new ArrayList<>();
        p.swingQ.add(t);
        if (p.swingQ.size() > 20) p.swingQ.remove(0);
        bhSwing(p, t);
    }

    // Auto block-hit: blocking with the sword right after a hit, every hit, at the same moment.
    private void bhSwing(Player p, double t) {
        if (!SWORDS.contains(p.held) || p.use) return;
        if (p.bhPend == null) p.bhPend = new ArrayList<>();
        List<BhSwing> q = p.bhPend;
        if (!q.isEmpty() && t - q.get(q.size() - 1).t < 20) return;   // the same swing twice
        bhFlush(p, t, true);
        q.add(new BhSwing(t));
    }

    private void bhBlock(Player p, double t) {
        List<BhSwing> q = p.bhPend;
        BhSwing s = q != null && !q.isEmpty() ? q.get(q.size() - 1) : null;
        if (s != null && s.blockAt == null && t - s.t <= cfg.blockHitAfterMs) s.blockAt = t;
    }

    /** A hit of theirs: someone near them hurt within a tick of the swing. */
    private boolean fightAt(Player p, double t) {
        double ms = 100;
        if (self != null) {
            boolean hurt = false;
            for (double h : selfHurts) if (Math.abs(h - t) <= ms) { hurt = true; break; }
            if (hurt && hypot(self.x - p.x, self.y - p.y, self.z - p.z) < 6) return true;
        }
        for (Player q : players.values()) {
            if (q == p || q.hurts == null) continue;
            boolean hurt = false;
            for (Hurt h : q.hurts) if (Math.abs(h.t - t) <= ms) { hurt = true; break; }
            if (!hurt) continue;
            Pos a = posAt(p, t), b = posAt(q, t);
            if (hypot(a.x - b.x, a.y - b.y, a.z - b.z) < 6) return true;
        }
        return false;
    }

    private void bhFlush(Player p, double t, boolean next) {
        Cfg c = cfg;
        if (p.bhPend == null) p.bhPend = new ArrayList<>();
        List<BhSwing> q = p.bhPend;
        // A swing is settled by the next swing (the block had to come before it) or after 400 ms.
        while (!q.isEmpty() && (next || t - q.get(0).t > c.blockHitAfterMs)) {
            BhSwing s = q.remove(0);
            if (!fightAt(p, s.t)) continue;
            if (p.bhHits == null) p.bhHits = new ArrayList<>();
            List<BhHit> H = p.bhHits;
            H.add(new BhHit(s.t, s.blockAt == null ? null : Js.round((s.blockAt - s.t) / TICK)));
            if (H.size() > c.blockHitHits) H.remove(0);
            checkBlockHit(p, t);
        }
    }

    private void checkBlockHit(Player p, double t) {
        Cfg c = cfg;
        List<BhHit> H = p.bhHits;
        if (H.size() < c.blockHitHits || H.get(H.size() - 1).t - H.get(0).t > c.blockHitSpanMs) return;
        List<BhHit> b = new ArrayList<>();
        for (BhHit x : H) if (x.del != null) b.add(x);
        if (b.size() < c.blockHitMin) return;
        // Same timing: most of the blocks within two neighbouring ticks of the hit.
        int best = 0;
        double at = 0;
        for (BhHit x : b) {
            int n = 0;
            for (BhHit y : b) if (y.del.equals(x.del) || y.del == x.del + 1) n++;
            if (n > best) { best = n; at = x.del; }
        }
        if ((double) best / b.size() < c.blockHitBand || stalled(H.get(0).t, t)) return;
        p.bhHits = new ArrayList<>();   // the next judgement needs 10 new hits
        add(p, "BlockHit", c.blockHitVL, "blocked with their sword right after " + b.size() + " of their last " + H.size() + " hits in " + fixed((H.get(H.size() - 1).t - H.get(0).t) / 1000, 1) + "s, " + best + " of them " + num(at) + "-" + num(at + 1) + " ticks after the hit - people who block-hit skip some (the most in 86 saved games was 7 of 10)", t, c.blockHitVL);
    }

    private void unblock(Player p, double t, double ms) {
        Cfg c = cfg;
        double swing = recentSwing(p, t, ms + 40, 40);
        // Only count it in a fight: someone near them got hurt around then.
        boolean fight = hitNearby(p, t, 400);
        p.unblocks.add(new Unblock(t, ms, swing != 0, fight));
        if (p.unblocks.size() > 40) p.unblocks.remove(0);
        int win = 0, quick = 0, zero = 0;
        for (Unblock u : p.unblocks) {
            if (!(t - u.t <= c.abWindow && u.fight)) continue;
            win++;
            if (u.ms <= 75 && u.swing) { quick++; if (u.ms == 0) zero++; }
        }
        if (quick >= c.abMinCycles && (double) quick / win >= c.abShare) {
            if (p.abAt != 0 && t - p.abAt < 3000) return;
            p.abAt = t;
            add(p, "AutoBlock", 1, "unblocked their sword for " + (zero == quick ? "less than a tick" : "exactly one tick") + " to hit and blocked again, " + quick + " of " + win + " times in " + num(Js.round(c.abWindow / 1000)) + "s (by hand it takes 2+ ticks)", t, c.abVL);
        }
    }

    private boolean hitNearby(Player p, double t, double ms) {
        if (self != null && Math.abs(selfHurtAt - t) <= ms && hypot(self.x - p.x, self.y - p.y, self.z - p.z) < 6) return true;
        for (Player q : players.values()) {
            if (q == p) continue;
            if (Math.abs(q.hurtAt - t) <= ms) {
                Pos a = posAt(p, t), b = posAt(q, t);
                if (hypot(a.x - b.x, a.y - b.y, a.z - b.z) < 6) return true;
            }
        }
        return false;
    }

    // AutoDefend: a full layer around a bed, faster than by hand. Beds near a block: only the
    // chunk columns around it are looked at, each scanned once until it changes.
    private List<Bed> bedsNear(int x, int z, int r) {
        List<Bed> out = new ArrayList<>();
        for (int cx = (x - r - 1) >> 4; cx <= (x + r + 1) >> 4; cx++) {
            for (int cz = (z - r - 1) >> 4; cz <= (z + r + 1) >> 4; cz++) {
                World.Column col = world.chunks.get(World.key(cx, cz));
                if (col == null) continue;
                if (col.beds == null) col.beds = World.bedsIn(col);
                out.addAll(col.beds);
            }
        }
        return out;
    }

    /** Myau AutoBedDef's fill order around a bed. */
    private static int[][] myauSlots(Bed bed) {
        int[][] fwdT = {{0, 1}, {-1, 0}, {0, -1}, {1, 0}}, leftT = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
        int[] fwd = fwdT[bed.dir], left = leftT[bed.dir];
        int fx = bed.x, fz = bed.z, hx = bed.hx, hz = bed.hz, y = bed.y;
        return new int[][] {
            {fx + left[0], y, fz + left[1]}, {fx - left[0], y, fz - left[1]},
            {hx + left[0], y, hz + left[1]}, {hx - left[0], y, hz - left[1]},
            {fx - fwd[0], y, fz - fwd[1]}, {hx + fwd[0], y, hz + fwd[1]},
            {fx, y + 1, fz}, {hx, y + 1, hz},
        };
    }

    private static int myauIndex(Place b, Bed bed) {
        int[][] s = myauSlots(bed);
        for (int i = 0; i < s.length; i++) if (s[i][0] == b.x && s[i][1] == b.y && s[i][2] == b.z) return i;
        return -1;
    }

    private void checkDefend(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        Bed bed = null;
        for (Bed b : bedsNear(pl.x, pl.z, c.defendRadius)) {
            if (pl.y >= b.y - 1 && pl.y <= b.y + 3 && Math.min(Math.max(Math.abs(pl.x - b.x), Math.abs(pl.z - b.z)), Math.max(Math.abs(pl.x - b.hx), Math.abs(pl.z - b.hz))) <= c.defendRadius) { bed = b; break; }
        }
        if (bed == null) return;
        pl.bed = bed;
        if (p.defendAt != 0 && t - p.defendAt < 8000) return;
        // 1) The exact order Myau's AutoBedDef fills the 8 blocks touching the bed.
        List<double[]> touch = new ArrayList<>();
        for (Place b : p.places) {
            if (b.bed == null || b.bed.k != bed.k || t - b.t > c.defendOrderMs) continue;
            int i = myauIndex(b, bed);
            if (i >= 0) touch.add(new double[] {i, b.t});
        }
        int run = 1, best = 1;
        double from = !touch.isEmpty() ? touch.get(0)[1] : t, bestFrom = from;
        for (int i = 1; i < touch.size(); i++) {
            if (touch.get(i)[0] > touch.get(i - 1)[0]) { run++; if (run > best) { best = run; bestFrom = from; } } else { run = 1; from = touch.get(i)[1]; }
        }
        // Myau always takes the FIRST empty slot: skipping an empty one and coming back later is a hand.
        int top = -1;
        for (double[] x : touch) top = Math.max(top, (int) x[0]);
        boolean filled = top >= 0;
        if (filled) {
            int[][] slots = myauSlots(bed);
            for (int i = 0; i < top; i++) {
                int s = world.get(slots[i][0], slots[i][1], slots[i][2]);
                if (!(s == -1 || (s > 0 && solid(s)))) { filled = false; break; }
            }
        }
        if (best >= c.defendOrder && (int) touch.get(touch.size() - 1)[0] == top && filled && !stalled(bestFrom, t)) {
            p.defendAt = t;
            double secs = (t - bestFrom) / 1000;
            add(p, "AutoDefend", best >= 7 ? 2 : 1.5, "placed " + best + " blocks around their bed in " + fixed(secs, 1) + "s in the exact order of an auto bed defense (left, right, left, right, ends, then on top)", t, c.defendVL);
            return;
        }
        // 2) Bed defense modules build layers of two block types and switch type with no delay.
        List<Place> recent = new ArrayList<>();
        for (Place b : p.places) if (b.bed != null && b.bed.k == bed.k && t - b.t <= c.defendSwapMs) recent.add(b);
        int swaps = 0;
        for (int i = 1; i < recent.size(); i++) if ((recent.get(i).state >> 4) != (recent.get(i - 1).state >> 4) && recent.get(i).t - recent.get(i - 1).t <= c.defendSwapGap) swaps++;
        if (swaps >= c.defendSwaps && recent.size() >= 6 && !stalled(recent.get(0).t, t)) {
            p.defendAt = t;
            add(p, "AutoDefend", 1.5, "placed " + recent.size() + " blocks around their bed in " + fixed((t - recent.get(0).t) / 1000, 1) + "s, switching block type " + swaps + " times with no delay (by hand a switch takes 3+ ticks)", t, c.defendVL);
            return;
        }
        // 3) Simply too fast: only faster than any hand, 13 or more inside 1 s.
        List<Place> around = new ArrayList<>();
        for (Place b : p.places) if (b.bed != null && b.bed.k == bed.k && t - b.t <= c.defendMs) around.add(b);
        if (around.size() >= c.defendBlocks && !stalled(around.get(0).t, t)) {
            double secs = (t - around.get(0).t) / 1000;
            p.defendAt = t;
            add(p, "AutoDefend", 1, "placed " + around.size() + " blocks around their bed in " + fixed(secs, 1) + "s (the fastest hands take about 1.3 s for 13)", t, c.defendVL);
        }
    }

    // AutoClutch: catching a fall with a head snap and blocks in a few ticks, only after being
    // knocked off.
    private void checkClutch(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        if (!knockedOff(p, t, 2500)) return;
        // A block at or under their feet, while they were in the air and falling.
        Pos before = posAt(p, t - 150);
        if (before.g || pl.y > Math.floor(pl.feetY + 0.01) - 1 || Math.abs(pl.x + 0.5 - pl.px) > 1.8 || Math.abs(pl.z + 0.5 - pl.pz) > 1.8) return;
        Pos pos = posAt(p, t - 250);
        if (!voidBelow(pos.x, pos.y, pos.z, 4, t - 600)) return;   // a fall that mattered
        if (stalled(t - 500, t)) return;
        pl.falling = fallingAt(p, t, pl.feetY);
        boolean anyFalling = false;
        for (Place b : p.places) if (t - b.t <= 400 && b.t <= t && b.falling) { anyFalling = true; break; }
        if (!anyFalling) return;
        double snap = 0;
        List<Rot> rs = new ArrayList<>();
        for (Rot r : p.rots) if (r.t >= t - 450 && r.t <= t + 60) rs.add(r);
        for (int i = 1; i < rs.size(); i++) {
            double d = hypot(wrap(rs.get(i).yaw - rs.get(i - 1).yaw), rs.get(i).pitch - rs.get(i - 1).pitch);
            // A hand knocked off flicks down from looking ahead or up; a clutch module turns the head
            // round while it already looks down at the blocks.
            if (rs.get(i).t - rs.get(i - 1).t <= 110 && rs.get(i - 1).pitch >= c.clutchSnapFromPitch && d > snap) snap = d;
        }
        boolean swapIn = false;
        if (p.heldHistory != null) for (Held h : p.heldHistory) if (isBlockItem(h.id) && !isBlockItem(h.prev) && t - h.t >= 0 && t - h.t <= 200) { swapIn = true; break; }
        int chain = 0;
        for (Place b : p.places) if (t - b.t <= 400 && b.y <= Math.floor(b.feetY + 0.01) - 1) chain++;
        double score = 0;
        List<String> bits = new ArrayList<>();
        if (snap >= 100) { score += 1; bits.add("turned their head " + num(Js.round(snap)) + "° in one update while looking down"); }
        if (swapIn) { score += 0.5; bits.add("switched to blocks right before"); }
        if (chain >= 5) { score += 1; bits.add("placed " + chain + " blocks under themselves in 0.4s"); }
        else if (chain >= 3) { score += 0.5; bits.add("placed " + chain + " blocks under themselves in 0.4s"); }
        if (score < c.clutchMinScore) return;
        score += 0.5;   // knocked off
        List<Place> caught = new ArrayList<>();
        for (Place b : p.places) if (t - b.t <= 400 && b.under) caught.add(b);
        if (caught.isEmpty()) caught.add(pl);
        proposeClutch(p, t, score, "knocked off and falling, " + String.join(", ", bits), caught);
    }

    // Auto clutch while being hit: blocks keep appearing under their feet while they're knocked
    // about in the air, in a flat line.
    private void checkHitClutch(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        if (p.hitClutchAt != 0 && t - p.hitClutchAt < 5000) return;
        List<Place> air = new ArrayList<>();
        for (Place b : p.places) if (t - b.t <= c.hitClutchMs && b.under && b.air) air.add(b);
        if (air.size() < c.hitClutchBlocks) return;
        int hits = 0;
        if (p.hurts != null) for (Hurt h : p.hurts) if (!h.fall && h.t >= air.get(0).t && h.t <= t) hits++;
        if (hits < c.hitClutchHits) return;
        // Climbing while hit (jump-bridging up a wall) isn't a clutch.
        if (pl.feetY - air.get(0).feetY > 0.5) return;
        Set<Integer> levels = new HashSet<>();
        for (Place b : air) levels.add(b.y);
        if (levels.size() > c.hitClutchLevels || stalled(air.get(0).t, t)) return;
        p.hitClutchAt = t;
        add(p, "AutoClutch", c.clutchVL, "kept putting blocks under their feet in mid-air while being hit: " + air.size() + " blocks in " + fixed((t - air.get(0).t) / 1000, 1) + "s, hit " + hits + " times meanwhile, all in a flat line - knocked about like that, a hand can't keep a block under itself", t, c.clutchVL);
    }

    // Safewalk / slow scaffold: bridging backwards in a straight line on the ground at
    // speed-bridging pace without a single crouch, head locked for seconds.
    private void checkSafewalk(Player p, Place pl) {
        Cfg c = cfg;
        double t = pl.t;
        SafeRun R = p.safeRun;
        if (!(pl.under && !pl.air && pl.pitch >= 45)) { if (R != null && t - R.last > 100) p.safeRun = null; return; }
        if (R != null && t - R.last > c.safeGapMs) R = null;
        if (R == null) {
            R = p.safeRun = new SafeRun();
            R.t0 = t; R.last = t; R.x0 = pl.x; R.z0 = pl.z; R.px0 = pl.px; R.pz0 = pl.pz; R.yaw0 = pl.yaw; R.pmin = pl.pitch; R.pmax = pl.pitch;
        }
        R.n++;
        // The head settles over the first two blocks; from the third on it has to stay put.
        if (R.n == 3) { R.t3 = t; R.yaw0 = pl.yaw; R.ymin = R.ymax = 0; R.pmin = R.pmax = pl.pitch; }
        if (R.n > 3) {
            for (Rot r : p.rots) if (r.t > R.last && r.t <= t + 5) look(R, r.yaw, r.pitch);
            look(R, pl.yaw, pl.pitch);
        }
        // A crouch from the third block on, or the head moving: not this.
        if (R.n >= 3) {
            if (p.sneak) R.broken = true;
            else for (Crouch x : p.crouches) if (x.t - x.ms >= R.t3) { R.broken = true; break; }
        }
        if (R.ymax - R.ymin > c.safeHeadDeg || R.pmax - R.pmin > c.safeHeadDeg) R.broken = true;
        R.last = t;
        if (R.broken || R.done) return;
        Boolean aim = couldAim(p, pl);
        if (Boolean.FALSE.equals(aim)) R.bad++;
        if (aim != null) R.aimed++;
        if (R.n < c.safeMinBlocks || t - R.t0 < c.safeMinMs) return;
        double dx = pl.px - R.px0, dz = pl.pz - R.pz0, secs = (t - R.t0) / 1000, speed = hypot(dx, dz) / secs;
        double bx = Math.abs(pl.x - R.x0), bz = Math.abs(pl.z - R.z0), diag = Math.min(bx, bz) / Math.max(1, Math.max(bx, bz));
        double back = adiff(R.yaw0 + (R.ymin + R.ymax) / 2, yawTo(dx, dz));
        if (diag >= c.safeMaxDiag && R.n >= c.diagMinBlocks && t - R.t0 >= c.diagMinMs && speed >= c.diagMinSpeed * speedMul(p, t)
                && back >= c.safeBack && R.ymax - R.ymin <= c.diagHeadDeg && R.pmax - R.pmin <= c.diagHeadDeg && !longStall(R.t0, t)) {
            R.done = true;
            add(p, "Scaffold", c.safeVL, "bridged backwards diagonally, " + R.n + " blocks in " + fixed(secs, 1) + "s (" + fixed(speed, 1) + " b/s), without crouching once and with their head dead still", t, c.keepYVL);
            return;
        }
        // Only a real gap in updates (our lag) holds it back: lag can't hide crouches.
        if (speed < c.safeMinSpeed || back < c.safeBack || diag >= c.safeMaxDiag || longStall(R.t0, t)) return;
        R.done = true;
        add(p, "Scaffold", c.safeVL, "bridged backwards in a straight line, " + R.n + " blocks in " + fixed(secs, 1) + "s (" + fixed(speed, 1) + " b/s), without crouching once and with their head locked" + (R.bad != 0 ? " (" + R.bad + " of " + R.aimed + " blocks placed where they couldn't have aimed)" : "") + " - like safewalk: at that pace hands shift at every block, unless bridging diagonally (breezily) or facing forward (godbridge)", t, c.keepYVL);
    }

    private boolean longStall(double t0, double t) {
        for (Stall s : stalls) if (!s.tp && s.to - s.from >= 600 && s.to >= t0 - 300 && s.from <= t) return true;
        return false;
    }

    private static void look(SafeRun R, double yaw, double pitch) {
        double d = wrap(yaw - R.yaw0);
        R.ymin = Math.min(R.ymin, d); R.ymax = Math.max(R.ymax, d); R.pmin = Math.min(R.pmin, pitch); R.pmax = Math.max(R.pmax, pitch);
    }

    /** Really falling at time t: coming down, a block or more below the highest point of the last 1.5 s. */
    private boolean fallingAt(Player p, double t, double feetY) {
        Pos before = posAt(p, t - 150);
        double peak = -1e9;
        for (Pos e : p.track) if (e.t <= t && t - e.t <= 1500) peak = Math.max(peak, e.y);
        return feetY < before.y - 0.1 && peak - feetY >= 1;
    }

    // A clutch only counts once it has worked: they land on the blocks they placed.
    private void proposeClutch(Player p, double t, double score, String reason, List<Place> blocks) {
        Clutch c = p.clutchPend;
        if (c != null && t - c.t0 < 2000) {
            if (score > c.score) { c.score = score; c.reason = reason; }
            for (Place b : blocks) {
                boolean has = false;
                for (int[] o : c.blocks) if (o[0] == b.x && o[1] == b.y && o[2] == b.z) { has = true; break; }
                if (!has) c.blocks.add(new int[] {b.x, b.y, b.z});
            }
            c.t = t;
        } else {
            c = p.clutchPend = new Clutch();
            c.t0 = t; c.t = t; c.score = score; c.reason = reason;
            for (Place b : blocks) c.blocks.add(new int[] {b.x, b.y, b.z});
        }
        checkClutchLanded(p, t);
    }

    private void checkClutchLanded(Player p, double t) {
        Clutch c = p.clutchPend;
        if (c == null) return;
        double low = Double.POSITIVE_INFINITY;
        for (int[] b : c.blocks) low = Math.min(low, b[1]);
        if (t - c.t > 1500 || p.y < low - 2) { p.clutchPend = null; return; }
        if (!p.onGround) return;
        boolean on = false;
        for (int[] b : c.blocks) if (Math.abs(b[0] + 0.5 - p.x) <= 1.3 && Math.abs(b[2] + 0.5 - p.z) <= 1.3 && Math.abs(p.y - (b[1] + 1)) <= 0.6) { on = true; break; }
        if (!on) return;
        p.clutchPend = null;
        // One clutch: judged again as more blocks come, counting only what's new.
        boolean same = p.clutchAt != 0 && c.t0 - p.clutchAt < 2000;
        double had = same ? p.clutchScore : 0;
        if (c.score <= had) return;
        if (!same) { p.clutchAt = c.t0; p.clutches++; }
        p.clutchScore = c.score;
        add(p, "AutoClutch", c.score - had, c.reason + ", and landed on them" + (p.clutches > 1 ? " (" + p.clutches + " times this game)" : ""), t, cfg.clutchVL);
    }
}
