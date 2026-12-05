package prism.builtin.anticheat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A made-up Bed Wars moment for {@link CheckTest}: players, blocks and the server's updates about
 * them, fed to the checks the way the packets would be, 20 ticks a second.
 */
final class Sim {
    static final int STONE = 1 << 4, WOOL = 35 << 4, BED = 26 << 4;
    static final int SWORD = 276, PICKAXE = 278, SHEARS = 359, WOOL_ITEM = 35, FIREBALL = 385;

    final Engine e = new Engine((p, check, vl, reason, t) -> flagged(check, reason), new Cfg());
    double t = 1e12;
    /** Each check's flags (the score reached its limit), with the reason. */
    final Map<String, List<String>> flags = new LinkedHashMap<>();
    /** Every score step, for when a test fails. */
    final List<String> steps = new ArrayList<>();
    private final Map<Integer, double[]> pos = new LinkedHashMap<>();
    private int nextId = 10;

    Sim() {
        e.trace = (p, check, amount, reason, at, limit) -> steps.add(p.name + " " + check + " +" + amount + ": " + reason);
        // the chunks around the middle are known (and empty: the void), as in a game
        for (int cx = -6; cx <= 6; cx++) for (int cz = -6; cz <= 6; cz++) e.world.chunks.put(World.key(cx, cz), new World.Column(cx, cz));
    }

    private void flagged(String check, String reason) { flags.computeIfAbsent(check, k -> new ArrayList<>()).add(reason); }

    boolean flagged(String check) { return flags.containsKey(check); }

    /** A box of blocks already there (an island, a bridge), not placed by anyone. */
    void fill(int x0, int y0, int z0, int x1, int y1, int z1, int state) {
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) e.world.set(x, y, z, state);
    }

    int spawn(String name, double x, double y, double z) {
        int id = nextId++;
        Ev d = new Ev();
        d.id = id; d.uuid = "uuid-" + name; d.name = name; d.x = x; d.y = y; d.z = z;
        e.feed("spawn", d, t);
        pos.put(id, new double[] {x, y, z});
        return id;
    }

    double[] at(int id) { return pos.get(id); }

    private int bystander = -1, step;

    /**
     * Someone pacing far away: the server's updates keep coming every tick, as in a real game (a
     * moment with no updates at all looks like lag, and the checks hold off then).
     */
    void bystander() {
        fill(-40, 60, -40, -36, 60, -36, STONE);
        bystander = spawn("Bystander", -38, 61, -38);
    }

    void tick() {
        t += 50;
        if (bystander >= 0) move(bystander, (step++ & 1) == 0 ? 0.2 : -0.2, 0, 0, true);
    }

    void ticks(int n) { for (int i = 0; i < n; i++) tick(); }

    /** A relative move (what Hypixel sends for small moves). */
    void move(int id, double dx, double dy, double dz, boolean ground) {
        double[] p = pos.get(id);
        // the server sends positions in 1/32 of a block
        double nx = Math.round((p[0] + dx) * 32) / 32.0, ny = Math.round((p[1] + dy) * 32) / 32.0, nz = Math.round((p[2] + dz) * 32) / 32.0;
        Ev d = new Ev();
        d.id = id; d.dx = nx - p[0]; d.dy = ny - p[1]; d.dz = nz - p[2]; d.onGround = ground;
        p[0] = nx; p[1] = ny; p[2] = nz;
        e.feed("move", d, t);
    }

    void moveLook(int id, double dx, double dy, double dz, boolean ground, double yaw, double pitch) {
        move(id, dx, dy, dz, ground);
        look(id, yaw, pitch, ground);
    }

    void teleport(int id, double x, double y, double z, boolean ground) {
        Ev d = new Ev();
        d.id = id; d.x = x; d.y = y; d.z = z; d.onGround = ground;
        pos.put(id, new double[] {x, y, z});
        e.feed("teleport", d, t);
    }

    void look(int id, double yaw, double pitch, Boolean ground) {
        Ev d = new Ev();
        d.id = id; d.yaw = yaw; d.pitch = pitch; d.onGround = ground;
        e.feed("look", d, t);
    }

    void head(int id, double yaw) {
        Ev d = new Ev();
        d.id = id; d.yaw = yaw;
        e.feed("head", d, t);
    }

    void swing(int id) {
        Ev d = new Ev();
        d.id = id;
        e.feed("swing", d, t);
    }

    void hurt(int id) {
        Ev d = new Ev();
        d.id = id;
        e.feed("hurt", d, t);
    }

    void velocity(int id) {
        Ev d = new Ev();
        d.id = id;
        e.feed("velocity", d, t);
    }

    /** Entity flags: 0x02 sneaking, 0x08 sprinting, 0x10 using an item (blocking with a sword). */
    void flags(int id, int flags) {
        Ev d = new Ev();
        d.id = id; d.flags = flags; d.only0 = true;
        e.feed("meta", d, t);
    }

    void hold(int id, int item) {
        Ev d = new Ev();
        d.id = id; d.slot = 0; d.itemId = item;
        e.feed("equip", d, t);
    }

    void block(int x, int y, int z, int state) {
        Ev d = new Ev();
        d.x = x; d.y = y; d.z = z; d.state = state;
        e.feed("block", d, t);
    }

    /** Someone's block cracks: stage 0-9, or -1 when they stop. */
    void crack(int id, int x, int y, int z, int stage) {
        Ev d = new Ev();
        d.id = id; d.x = x; d.y = y; d.z = z; d.stage = stage;
        e.feed("breakAnim", d, t);
    }

    /** A thrown object (63 fireball, 62 egg, 65 pearl) and its speed in 1/8000 block per tick. */
    int object(int type, double x, double y, double z, double vx, double vy, double vz) {
        int id = nextId++;
        Ev d = new Ev();
        d.id = id; d.type = type; d.x = x; d.y = y; d.z = z;
        e.feed("object", d, t);
        objectSpeed(id, vx, vy, vz);
        return id;
    }

    void objectSpeed(int id, double vx, double vy, double vz) {
        Ev d = new Ev();
        d.id = id; d.vx = vx; d.vy = vy; d.vz = vz;
        e.feed("velocity", d, t);
    }

    void objectAt(int id, double x, double y, double z) {
        Ev d = new Ev();
        d.id = id; d.x = x; d.y = y; d.z = z;
        e.feed("teleport", d, t);
    }

    String report() {
        StringBuilder sb = new StringBuilder();
        sb.append("flags ").append(flags.keySet());
        int from = Math.max(0, steps.size() - 12);
        for (int i = from; i < steps.size(); i++) sb.append("\n      ").append(steps.get(i));
        return sb.toString();
    }
}
