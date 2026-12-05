package prism.builtin.anticheat;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feeds the checks what the server says about other players, the same way the proxy did, and
 * passes on who got flagged. Used by the plugin in the game and by the bench on recordings.
 * Not thread-safe: the caller holds a lock.
 */
final class Adapter {
    /** A flag that passed the name and teammate rules. */
    interface Listener { void flag(Engine.Player p, String name, String check, double vl, String reason, double t); }

    static final class Team {
        final String name;
        String prefix = "", suffix = "";
        Team(String name) { this.name = name; }
    }

    final Engine engine;
    private final Listener listener;
    /** uuid -> name, from the tab list */
    final Map<String, String> uuidToName = new HashMap<>();
    /** scoreboard teams, and which team each name is on */
    final Map<String, Team> teams = new HashMap<>();
    final Map<String, String> teamOfName = new HashMap<>();
    /** object id -> {vx, vy, vz, real time} that came before its spawn */
    private final Map<Integer, double[]> objectVel = new LinkedHashMap<>();
    Integer selfEid;
    private Float myHealth;
    /** Your name as the tab list shows it (your nick while nicked); null: never a teammate. */
    volatile String myName;
    /**
     * A fireball's starting speed comes in its spawn packet. The proxy's code read it, but the
     * packet library its test bench used names the field differently, so the bench never saw it
     * (and Anti Fireball could only compare one send-back with another). Off only for the bench.
     */
    boolean spawnVelocity = true;
    /** Teammates are left out (live games only). */
    boolean skipTeammates = true;

    Adapter(Cfg cfg, Listener listener) {
        this.listener = listener;
        this.engine = new Engine(this::onFlag, cfg);
        // Team colour from the name prefix: hitting a teammate does nothing, so it can't be knockback on them.
        this.engine.teams = q -> {
            String n = nameOf(q);
            Team team = n == null ? null : teamOf(n);
            return team == null ? null : colour(team.prefix);
        };
    }

    void reset() {
        engine.reset();
        objectVel.clear();
    }

    /** A new world: everything starts again, names too (the tab list fills them in again). */
    void world() {
        reset();
        uuidToName.clear();
    }

    Team teamOf(String name) {
        String k = teamOfName.get(name);
        return k == null ? null : teams.get(k);
    }

    String nameOf(Engine.Player p) {
        if (p.name == null && p.uuid != null) p.name = uuidToName.get(p.uuid);
        return p.name;
    }

    private void onFlag(Engine.Player p, String check, double vl, String reason, double t) {
        String name = nameOf(p);
        // (NPCs and Watchdog's fake players have scrambled §k names.)
        if (name == null || name.startsWith("§k")) return;
        if (skipTeammates && teammate(name)) return;
        listener.flag(p, name, check, vl, reason, t);
    }

    private static final Pattern BEDWARS_TEAMS = Pattern.compile("^(red|blue|green|yellow|aqua|white|pink|gray|grey)\\d*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE = Pattern.compile("§([0-9a-fA-F])");

    /** Which Bed Wars team a tab team is: its name (Red, Blue...) or its team letter's colour. */
    static String teamKey(Team team) {
        if (team == null) return null;
        Matcher m = BEDWARS_TEAMS.matcher(team.name);
        if (m.find()) return m.group(1).toLowerCase().replace("grey", "gray");
        String letter = team.prefix.replaceAll("§.", "").trim();
        if (!letter.matches("[A-Za-z]")) return null;
        return colour(team.prefix);
    }

    static String colour(String prefix) {
        if (prefix == null) return null;
        Matcher m = CODE.matcher(prefix);
        return m.find() ? m.group(1).toLowerCase() : null;
    }

    /** On your own team (unsure: no). */
    boolean teammate(String name) {
        String me = myName;
        String mine = me == null ? null : teamKey(teamOf(me));
        return mine != null && mine.equals(teamKey(teamOf(name)));
    }

    // ------------------------------------------------------------------ packets

    private void feed(String type, Ev d, double t) {
        try {
            engine.feed(type, d, t);
        } catch (RuntimeException e) {
            // a bad packet or a bug: never break the game over it
            if (onError != null) onError.accept(type, e);
        }
    }

    java.util.function.BiConsumer<String, RuntimeException> onError;

    private static double angle(int b) { return b * 360.0 / 256; }

    /** You moved (your own position packets). */
    void self(double x, double y, double z, double t) {
        Ev d = new Ev();
        d.x = x; d.y = y; d.z = z;
        feed("self", d, t);
    }

    /** You placed a block. */
    void selfPlace(double t) { feed("selfPlace", new Ev(), t); }

    /** The tab list and the teams (kept here: the game's own are for the client thread). */
    void track(Wire.Pk p) {
        if (p.name.equals("scoreboard_team")) {
            if (p.mode == 0 || p.mode == 2) {
                Team team = new Team(p.team);
                team.prefix = p.prefix; team.suffix = p.suffix;
                teams.put(p.team, team);
            }
            if (p.mode == 1) teams.remove(p.team);
            if (p.mode == 0 || p.mode == 3) for (String n : p.players) teamOfName.put(n, p.team);
            if (p.mode == 4) for (String n : p.players) if (p.team.equals(teamOfName.get(n))) teamOfName.remove(n);
        } else if (p.name.equals("player_info")) {
            for (Object[] e : p.info) if (e[1] != null) uuidToName.put((String) e[0], (String) e[1]);
        }
    }

    /** One packet from the server, at engine time {@code t} ({@code real}: the wall clock). */
    void packet(Wire.Pk p, double t, double real) {
        Ev d = new Ev();
        switch (p.name) {
            case "login":
                selfEid = p.entityId;
                world();
                break;
            case "respawn":
                world();
                break;
            case "position":
                // A pearl keeps your head turned (relative rotation) and loads nothing new.
                if ((p.flags & 0x18) == 0) feed("selfTeleport", d, t);
                break;
            case "map_chunk":
                d.chunkX = p.chunkX; d.chunkZ = p.chunkZ; d.groundUp = p.groundUp; d.bitMap = p.bitMap; d.data = p.data;
                feed("chunk", d, t);
                break;
            case "map_chunk_bulk":
                d.xs = p.xs; d.zs = p.zs; d.bitMaps = p.bitMaps; d.data = p.data; d.columns = p.columns; d.sky = p.sky;
                feed("bulk", d, t);
                break;
            case "block_change":
                d.x = p.bx; d.y = p.by; d.z = p.bz; d.state = p.state;
                feed("block", d, t);
                break;
            case "multi_block_change":
                d.chunkX = p.chunkX; d.chunkZ = p.chunkZ; d.records = p.records;
                feed("multi", d, t);
                break;
            case "explosion":
                d.x = p.x; d.y = p.y; d.z = p.z;
                feed("explosion", d, t);
                break;
            case "named_entity_spawn":
                d.id = p.entityId; d.uuid = p.uuid; d.name = uuidToName.get(p.uuid);
                d.x = p.x / 32; d.y = p.y / 32; d.z = p.z / 32;
                d.yaw = angle(p.yaw); d.pitch = angle(p.pitch); d.item = p.currentItem;
                feed("spawn", d, t);
                break;
            case "spawn_entity": {
                d.id = p.entityId; d.type = p.type; d.x = p.x / 32; d.y = p.y / 32; d.z = p.z / 32;
                feed("object", d, t);
                // A thrown object's speed comes with it, or just before it.
                double[] early = objectVel.get(p.entityId);
                if (spawnVelocity && p.intField != 0 && p.vx != null) {
                    Ev v = new Ev();
                    v.id = p.entityId; v.vx = (double) p.vx; v.vy = (double) p.vy; v.vz = (double) p.vz;
                    feed("velocity", v, t);
                } else if (early != null && real - early[3] < 500) {
                    Ev v = new Ev();
                    v.id = p.entityId; v.vx = early[0]; v.vy = early[1]; v.vz = early[2];
                    feed("velocity", v, t);
                }
                objectVel.remove(p.entityId);
                break;
            }
            case "entity_destroy":
                d.ids = p.ids;
                feed("destroy", d, t);
                break;
            case "rel_entity_move":
                d.id = p.entityId; d.dx = p.dX / 32.0; d.dy = p.dY / 32.0; d.dz = p.dZ / 32.0; d.onGround = p.onGround;
                feed("move", d, t);
                break;
            case "entity_move_look":
                d.id = p.entityId; d.dx = p.dX / 32.0; d.dy = p.dY / 32.0; d.dz = p.dZ / 32.0; d.onGround = p.onGround;
                d.yaw = angle(p.yaw); d.pitch = angle(p.pitch);
                feed("move", d, t);
                break;
            case "entity_teleport":
                d.id = p.entityId; d.x = p.x / 32; d.y = p.y / 32; d.z = p.z / 32; d.onGround = p.onGround;
                d.yaw = angle(p.yaw); d.pitch = angle(p.pitch);
                feed("teleport", d, t);
                break;
            case "entity_look":
                d.id = p.entityId; d.yaw = angle(p.yaw); d.pitch = angle(p.pitch); d.onGround = p.onGround;
                feed("look", d, t);
                break;
            case "entity_head_rotation":
                d.id = p.entityId; d.yaw = angle(p.headYaw);
                feed("head", d, t);
                break;
            case "entity_velocity":
                d.id = p.entityId; d.vx = (double) p.vx; d.vy = (double) p.vy; d.vz = (double) p.vz;
                if (!engine.players.containsKey(p.entityId) && !engine.objects.containsKey(p.entityId)) {
                    objectVel.put(p.entityId, new double[] {p.vx, p.vy, p.vz, real});
                    if (objectVel.size() > 50) {
                        Iterator<Integer> it = objectVel.keySet().iterator();
                        it.next();
                        it.remove();
                    }
                }
                feed("velocity", d, t);
                break;
            case "entity_metadata":
                if (p.meta0 == null) break;
                // Only a packet with nothing but these flags means they toggled something.
                d.id = p.entityId; d.flags = p.meta0 == Integer.MIN_VALUE ? 0 : p.meta0; d.only0 = p.metaCount == 1;
                feed("meta", d, t);
                break;
            case "animation":
                if (p.animation == 0) { d.id = p.entityId; feed("swing", d, t); }
                else if (p.animation == 1) hurt(p.entityId, t);
                break;
            case "entity_status":
                if (p.status == 2) hurt(p.entityId, t);
                break;
            case "update_health":
                if (myHealth != null && p.health < myHealth) feed("selfHurt", d, t);
                myHealth = p.health;
                break;
            case "entity_effect":
                d.id = p.entityId; d.effectId = p.effectId; d.duration = p.duration;
                feed("effect", d, t);
                break;
            case "player_info":
                for (Object[] e : p.info) {
                    if (e[2] == null) continue;
                    Ev g = new Ev();
                    g.uuid = (String) e[0]; g.mode = (Integer) e[2];
                    feed("gamemode", g, t);
                }
                break;
            case "entity_equipment":
                d.id = p.entityId; d.slot = p.slot; d.itemId = p.itemId; d.meta = p.itemId == -1 ? 0 : p.itemDamage;
                feed("equip", d, t);
                break;
            case "update_attributes":
                if (!p.hasSpeed) break;
                // The Speed potion's modifier (0.2 per level).
                d.id = p.entityId; d.speedAmp = p.speedPotion != null ? (int) Js.round(p.speedPotion / 0.2) : 0;
                feed("attr", d, t);
                break;
            case "block_break_animation":
                d.id = p.entityId; d.x = p.bx; d.y = p.by; d.z = p.bz; d.stage = p.stage;
                feed("breakAnim", d, t);
                break;
            default:
                break;
        }
    }

    /** You getting hurt counts as a hit for AutoBlock (a cheater fighting you). */
    private void hurt(int id, double t) {
        Ev d = new Ev();
        if (selfEid != null && id == selfEid) { feed("selfHurt", d, t); return; }
        d.id = id;
        feed("hurt", d, t);
    }

    /** Jumping along a replay's timeline: a gap no check looks across, and scores again if back. */
    void jump(double from, double to, boolean back) {
        engine.addStall(from, to, false);
        if (back) engine.clearScores();
    }

    /** Every player seen, for /check. */
    Engine.Player find(String name) {
        java.util.LinkedHashSet<Engine.Player> seen = new java.util.LinkedHashSet<>(engine.byUuid.values());
        seen.addAll(engine.players.values());
        for (Engine.Player p : seen) {
            String n = nameOf(p);
            if (n != null && n.equalsIgnoreCase(name)) return p;
        }
        return null;
    }
}
